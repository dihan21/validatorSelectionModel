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
import org.hyperledger.besu.consensus.qbft.validator.ValidatorContractController.OnChainExclusionWindow;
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
 * <p>Every on-chain record is independently decoded and cryptographically verified via {@link
 * EquivocationEvidenceVerifier} before exclusion is permitted, and the contract's {@code
 * getExclusionWindow} provides the authoritative activation and expiry boundaries.
 */
public class ContractConfirmedEquivocationProvider
    implements ConsensusConfirmedEquivocationProvider {

  private static final Logger LOG =
      LoggerFactory.getLogger(ContractConfirmedEquivocationProvider.class);

  private final ValidatorContractController contractController;
  private final Address contractAddress;
  private final EquivocationEvidenceVerifier verifier;
  private final Predicate<BlockHeader> contractDeployedCheck;

  public ContractConfirmedEquivocationProvider(
      final ValidatorContractController contractController, final Address contractAddress) {
    this(
        contractController,
        contractAddress,
        new EquivocationEvidenceVerifier(),
        parentHeader -> parentHeader != null && parentHeader.getNumber() > 0);
  }

  public ContractConfirmedEquivocationProvider(
      final ValidatorContractController contractController,
      final Address contractAddress,
      final Predicate<BlockHeader> contractDeployedCheck) {
    this(
        contractController,
        contractAddress,
        new EquivocationEvidenceVerifier(),
        contractDeployedCheck);
  }

  public ContractConfirmedEquivocationProvider(
      final ValidatorContractController contractController,
      final Address contractAddress,
      final EquivocationEvidenceVerifier verifier) {
    this(
        contractController,
        contractAddress,
        verifier,
        parentHeader -> parentHeader != null && parentHeader.getNumber() > 0);
  }

  public ContractConfirmedEquivocationProvider(
      final ValidatorContractController contractController,
      final Address contractAddress,
      final EquivocationEvidenceVerifier verifier,
      final Predicate<BlockHeader> contractDeployedCheck) {
    this.contractController =
        Objects.requireNonNull(contractController, "contractController must not be null");
    this.contractAddress =
        Objects.requireNonNull(contractAddress, "contractAddress must not be null");
    this.verifier = Objects.requireNonNull(verifier, "verifier must not be null");
    this.contractDeployedCheck =
        Objects.requireNonNull(contractDeployedCheck, "contractDeployedCheck must not be null");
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
      final Set<Address> seenExcludedAuthors = new HashSet<>();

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

        final Optional<VerifiedPrepareEquivocation> verified =
            decodeAndVerify(onChain, evidenceId);
        if (verified.isEmpty()) {
          continue;
        }

        final VerifiedPrepareEquivocation evidence = verified.get();
        if (seenExcludedAuthors.contains(evidence.author())) {
          continue;
        }

        final OnChainExclusionWindow window =
            contractController.getExclusionWindow(
                parentHeader, contractAddress, evidence.author(), selectionCycle);
        if (window == null) {
          throw new IllegalStateException(
              "Null exclusion window returned by contract for validator="
                  + evidence.author()
                  + " at parentBlock="
                  + parentHeader.getNumber());
        }
        if (!window.excluded()) {
          continue;
        }

        final long activationCycle = window.activationCycle().longValueExact();
        final long expiryCycle = window.expiryCycle().longValueExact();
        if (selectionCycle < activationCycle || selectionCycle >= expiryCycle) {
          continue;
        }

        seenExcludedAuthors.add(evidence.author());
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

  private Optional<VerifiedPrepareEquivocation> decodeAndVerify(
      final OnChainEquivocationEvidence onChain, final Bytes32 evidenceId) {
    final Prepare firstPrepare;
    final Prepare secondPrepare;
    try {
      firstPrepare = Prepare.decode(onChain.firstPrepare());
      secondPrepare = Prepare.decode(onChain.secondPrepare());
    } catch (final RuntimeException e) {
      LOG.debug("Ignoring malformed on-chain PREPARE evidence id={}: {}", evidenceId, e.getMessage());
      return Optional.empty();
    }

    final Optional<VerifiedPrepareEquivocation> verifiedOpt =
        verifier.verify(firstPrepare, secondPrepare);
    if (verifiedOpt.isEmpty()) {
      LOG.debug("Ignoring cryptographically invalid on-chain equivocation id={}", evidenceId);
      return Optional.empty();
    }

    final VerifiedPrepareEquivocation verified = verifiedOpt.get();
    final long expectedHeight;
    final int expectedRound;
    try {
      expectedHeight = onChain.blockHeight().longValueExact();
      expectedRound = onChain.roundNumber().intValueExact();
    } catch (final ArithmeticException e) {
      LOG.debug("Ignoring on-chain equivocation id={} with out-of-range metadata", evidenceId);
      return Optional.empty();
    }

    if (!verified.author().equals(onChain.validator())
        || verified.roundIdentifier().getSequenceNumber() != expectedHeight
        || verified.roundIdentifier().getRoundNumber() != expectedRound
        || !ReputationContractUpdateService.computeEvidenceId(verified).equals(evidenceId)) {
      LOG.debug(
          "Ignoring on-chain equivocation id={} due to metadata/ID mismatch with verified evidence",
          evidenceId);
      return Optional.empty();
    }

    return Optional.of(verified);
  }
}
