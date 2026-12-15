/*
 * Copyright contributors to Besu.
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with
 * the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on
 * an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations under the License.
 *
 * SPDX-License-Identifier: Apache-2.0
 */
package org.hyperledger.besu.consensus.qbft.validator;

import org.hyperledger.besu.consensus.qbft.core.messagewrappers.Prepare;
import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceVerifier;
import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceVerifier.VerifiedPrepareEquivocation;
import org.hyperledger.besu.consensus.qbft.validator.ValidatorContractController.OnChainEquivocationEvidence;
import org.hyperledger.besu.datatypes.Address;
import org.hyperledger.besu.ethereum.core.BlockHeader;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

import org.apache.tuweni.bytes.Bytes32;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Consensus-confirmed {@link ConsensusConfirmedEquivocationProvider} backed by {@code
 * ReputationManager.sol} evaluated at the exact finalized parent block header state.
 *
 * <p>Every on-chain record is evaluated strictly against its own {@code inclusionBlock} and {@code
 * activationCycle} window, independently decoded and cryptographically verified via {@link
 * EquivocationEvidenceVerifier}, and checked against the deterministic historical QBFT committee at
 * the offence height before exclusion is permitted.
 */
public class ContractConfirmedEquivocationProvider
    implements ConsensusConfirmedEquivocationProvider {

  private static final Logger LOG =
      LoggerFactory.getLogger(ContractConfirmedEquivocationProvider.class);

  private static final long EXCLUSION_CYCLES =
      TemporaryEquivocationExclusionPolicy.DEFAULT_EXCLUSION_CYCLES;

  /**
   * Resolves the deterministic, consensus-agreed QBFT validator committee authorized for a
   * historical block height on {@code parentHeader}'s chain.
   */
  @FunctionalInterface
  public interface HistoricalCommitteeProvider {
    /**
     * Returns the authorized QBFT committee for {@code offenceHeight}, or empty if historical
     * committee information is unavailable.
     *
     * @param parentHeader the finalized parent block header being evaluated
     * @param offenceHeight the historical block height at which the alleged equivocation occurred
     * @return authorized committee addresses, or empty if unavailable
     */
    Optional<Collection<Address>> getHistoricalCommittee(
        BlockHeader parentHeader, long offenceHeight);
  }

  private static final HistoricalCommitteeProvider UNAVAILABLE_COMMITTEE_PROVIDER =
      (parentHeader, offenceHeight) -> Optional.empty();

  private final ValidatorContractController contractController;
  private final Address contractAddress;
  private final EquivocationEvidenceVerifier verifier;
  private final Predicate<BlockHeader> contractDeployedCheck;
  private final HistoricalCommitteeProvider historicalCommitteeProvider;

  public ContractConfirmedEquivocationProvider(
      final ValidatorContractController contractController, final Address contractAddress) {
    this(
        contractController,
        contractAddress,
        new EquivocationEvidenceVerifier(),
        parentHeader -> parentHeader != null && parentHeader.getNumber() > 0,
        UNAVAILABLE_COMMITTEE_PROVIDER);
  }

  public ContractConfirmedEquivocationProvider(
      final ValidatorContractController contractController,
      final Address contractAddress,
      final Predicate<BlockHeader> contractDeployedCheck) {
    this(
        contractController,
        contractAddress,
        new EquivocationEvidenceVerifier(),
        contractDeployedCheck,
        UNAVAILABLE_COMMITTEE_PROVIDER);
  }

  public ContractConfirmedEquivocationProvider(
      final ValidatorContractController contractController,
      final Address contractAddress,
      final Predicate<BlockHeader> contractDeployedCheck,
      final HistoricalCommitteeProvider historicalCommitteeProvider) {
    this(
        contractController,
        contractAddress,
        new EquivocationEvidenceVerifier(),
        contractDeployedCheck,
        historicalCommitteeProvider);
  }

  public ContractConfirmedEquivocationProvider(
      final ValidatorContractController contractController,
      final Address contractAddress,
      final EquivocationEvidenceVerifier verifier) {
    this(
        contractController,
        contractAddress,
        verifier,
        parentHeader -> parentHeader != null && parentHeader.getNumber() > 0,
        UNAVAILABLE_COMMITTEE_PROVIDER);
  }

  public ContractConfirmedEquivocationProvider(
      final ValidatorContractController contractController,
      final Address contractAddress,
      final EquivocationEvidenceVerifier verifier,
      final Predicate<BlockHeader> contractDeployedCheck) {
    this(
        contractController,
        contractAddress,
        verifier,
        contractDeployedCheck,
        UNAVAILABLE_COMMITTEE_PROVIDER);
  }

  public ContractConfirmedEquivocationProvider(
      final ValidatorContractController contractController,
      final Address contractAddress,
      final EquivocationEvidenceVerifier verifier,
      final Predicate<BlockHeader> contractDeployedCheck,
      final HistoricalCommitteeProvider historicalCommitteeProvider) {
    this.contractController =
        Objects.requireNonNull(contractController, "contractController must not be null");
    this.contractAddress =
        Objects.requireNonNull(contractAddress, "contractAddress must not be null");
    this.verifier = Objects.requireNonNull(verifier, "verifier must not be null");
    this.contractDeployedCheck =
        Objects.requireNonNull(contractDeployedCheck, "contractDeployedCheck must not be null");
    this.historicalCommitteeProvider =
        Objects.requireNonNull(
            historicalCommitteeProvider, "historicalCommitteeProvider must not be null");
  }

  @Override
  public Collection<ConfirmedEquivocation> getConfirmedEquivocations(final long selectionCycle) {
    // Never query arbitrary latest state without an explicit parent block header.
    throw new IllegalStateException(
        "Consensus-confirmed equivocation query requires an explicit parent BlockHeader for cycle "
            + selectionCycle);
  }

  @Override
  public Collection<ConfirmedEquivocation> getConfirmedEquivocations(
      final BlockHeader parentHeader, final long selectionCycle) {
    if (parentHeader == null || !contractDeployedCheck.test(parentHeader)) {
      return List.of();
    }

    try {
      final BigInteger count =
          contractController.getEquivocationCount(parentHeader, contractAddress);
      if (count == null) {
        throw new IllegalStateException(
            "Null equivocation count returned by contract at parentBlock="
                + parentHeader.getNumber());
      }
      if (count.signum() <= 0) {
        return List.of();
      }

      final int totalRecords = count.intValueExact();
      final List<ConfirmedEquivocation> confirmed = new ArrayList<>();
      final Set<Bytes32> seenEvidenceIds = new HashSet<>();
      final Set<OffenceKey> handledVerifiedOffences = new HashSet<>();
      final Set<Address> seenExcludedAuthors = new HashSet<>();
      final long parentBlockNumber = parentHeader.getNumber();

      for (int i = 0; i < totalRecords; i++) {
        final Bytes32 evidenceId =
            contractController.getEquivocationEvidenceIdAt(
                parentHeader, contractAddress, BigInteger.valueOf(i));
        if (evidenceId == null || !seenEvidenceIds.add(evidenceId)) {
          continue;
        }

        final OnChainEquivocationEvidence onChain =
            contractController.getEquivocationEvidence(parentHeader, contractAddress, evidenceId);
        if (onChain == null || !onChain.evidenceExists()) {
          continue;
        }

        // Fix 1: Validate this record's own inclusion block and exclusion window.
        final long inclusionBlock;
        final long activationCycle;
        final long expiryCycle;
        try {
          if (onChain.inclusionBlock() == null || onChain.activationCycle() == null) {
            LOG.debug(
                "Ignoring on-chain equivocation id={} due to missing inclusion/activation metadata",
                evidenceId);
            continue;
          }
          inclusionBlock = onChain.inclusionBlock().longValueExact();
          activationCycle = onChain.activationCycle().longValueExact();
          if (inclusionBlock < 0
              || inclusionBlock > parentBlockNumber
              || activationCycle != Math.addExact(inclusionBlock, 1L)) {
            LOG.debug(
                "Ignoring on-chain equivocation id={} with inconsistent inclusionBlock={} activationCycle={} at parentBlock={}",
                evidenceId,
                inclusionBlock,
                activationCycle,
                parentBlockNumber);
            continue;
          }
          expiryCycle = Math.addExact(activationCycle, EXCLUSION_CYCLES);
        } catch (final ArithmeticException e) {
          LOG.debug(
              "Ignoring on-chain equivocation id={} with out-of-range inclusion/activation window",
              evidenceId);
          continue;
        }

        // Fix 2 & Fix 3: Independently verify offence height, signatures, and historical committee
        // before applying deterministic offence-level deduplication. Only a verified record may
        // claim an (author, height, round) offence slot; fabricated records never reserve it.
        final Optional<VerifiedPrepareEquivocation> verified =
            decodeAndVerify(onChain, evidenceId, parentHeader, inclusionBlock);
        if (verified.isEmpty()) {
          continue;
        }

        final VerifiedPrepareEquivocation evidence = verified.get();
        final OffenceKey offenceKey =
            new OffenceKey(
                evidence.author(),
                evidence.roundIdentifier().getSequenceNumber(),
                evidence.roundIdentifier().getRoundNumber());
        if (!handledVerifiedOffences.add(offenceKey)) {
          LOG.debug(
              "Ignoring duplicate verified evidence id={} for already-handled offence={}",
              evidenceId,
              offenceKey);
          continue;
        }

        if (selectionCycle < activationCycle || selectionCycle >= expiryCycle) {
          continue;
        }

        if (!seenExcludedAuthors.add(evidence.author())) {
          continue;
        }

        confirmed.add(new ConfirmedEquivocation(evidence, activationCycle));
      }

      return List.copyOf(confirmed);
    } catch (final RuntimeException e) {
      throw new IllegalStateException(
          "Failed to query consensus-confirmed equivocation evidence at parentBlock="
              + parentHeader.getNumber()
              + " ("
              + parentHeader.getHash()
              + ")",
          e);
    }
  }

  private record OffenceKey(Address author, long blockHeight, int roundNumber) {}

  private Optional<VerifiedPrepareEquivocation> decodeAndVerify(
      final OnChainEquivocationEvidence onChain,
      final Bytes32 evidenceId,
      final BlockHeader parentHeader,
      final long inclusionBlock) {
    final long expectedHeight;
    final int expectedRound;
    try {
      if (onChain.blockHeight() == null || onChain.roundNumber() == null) {
        LOG.debug("Ignoring on-chain equivocation id={} with missing height/round", evidenceId);
        return Optional.empty();
      }
      expectedHeight = onChain.blockHeight().longValueExact();
      expectedRound = onChain.roundNumber().intValueExact();
    } catch (final ArithmeticException e) {
      LOG.debug("Ignoring on-chain equivocation id={} with out-of-range metadata", evidenceId);
      return Optional.empty();
    }

    if (expectedHeight <= 0
        || expectedHeight > inclusionBlock
        || expectedHeight > parentHeader.getNumber()
        || expectedRound < 0) {
      LOG.debug(
          "Ignoring on-chain equivocation id={} with invalid or future offence height={} round={} (inclusionBlock={}, parentBlock={})",
          evidenceId,
          expectedHeight,
          expectedRound,
          inclusionBlock,
          parentHeader.getNumber());
      return Optional.empty();
    }

    final Prepare firstPrepare;
    final Prepare secondPrepare;
    try {
      firstPrepare = Prepare.decode(onChain.firstPrepare());
      secondPrepare = Prepare.decode(onChain.secondPrepare());
    } catch (final RuntimeException e) {
      LOG.debug(
          "Ignoring malformed on-chain PREPARE evidence id={}: {}", evidenceId, e.getMessage());
      return Optional.empty();
    }

    final Optional<VerifiedPrepareEquivocation> verifiedOpt =
        verifier.verify(firstPrepare, secondPrepare);
    if (verifiedOpt.isEmpty()) {
      LOG.debug("Ignoring cryptographically invalid on-chain equivocation id={}", evidenceId);
      return Optional.empty();
    }

    final VerifiedPrepareEquivocation verified = verifiedOpt.get();
    if (!verified.author().equals(onChain.validator())
        || verified.roundIdentifier().getSequenceNumber() != expectedHeight
        || verified.roundIdentifier().getRoundNumber() != expectedRound
        || !ReputationContractUpdateService.computeEvidenceId(verified).equals(evidenceId)) {
      LOG.debug(
          "Ignoring on-chain equivocation id={} due to metadata/ID mismatch with verified evidence",
          evidenceId);
      return Optional.empty();
    }

    final Optional<Collection<Address>> historicalCommittee =
        historicalCommitteeProvider.getHistoricalCommittee(parentHeader, expectedHeight);
    if (historicalCommittee.isEmpty() || historicalCommittee.get().isEmpty()) {
      LOG.warn(
          "Historical QBFT committee unavailable for offenceHeight={} (evidence id={}); refusing to accept evidence without deterministic historical committee proof",
          expectedHeight,
          evidenceId);
      return Optional.empty();
    }

    if (!historicalCommittee.get().contains(verified.author())) {
      LOG.warn(
          "Ignoring on-chain equivocation id={}: signer {} was not a member of historical QBFT committee at height={}",
          evidenceId,
          verified.author(),
          expectedHeight);
      return Optional.empty();
    }

    return Optional.of(verified);
  }
}
