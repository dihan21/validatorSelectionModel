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

import org.hyperledger.besu.consensus.common.bft.BftBlockInterface;
import org.hyperledger.besu.consensus.common.validator.ValidatorProvider;
import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceStore;
import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceVerifier;
import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceVerifier.VerifiedPrepareEquivocation;
import org.hyperledger.besu.consensus.qbft.core.statemachine.OnlineValidatorTracker;
import org.hyperledger.besu.datatypes.Address;
import org.hyperledger.besu.datatypes.Hash;
import org.hyperledger.besu.ethereum.chain.Blockchain;
import org.hyperledger.besu.ethereum.core.BlockHeader;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class ReputationContractUpdateService {

  private static final Logger LOG = LoggerFactory.getLogger(ReputationContractUpdateService.class);

  private final Blockchain blockchain;
  private final ValidatorProvider validatorProvider;
  private final Address localAddress;
  private final Address contractAddress;
  private final ReputationContractTransactionSender transactionSender;
  private final BftBlockInterface bftBlockInterface;
  private final OnlineValidatorTracker onlineValidatorTracker;
  private final SelectedCommitteeStore selectedCommitteeStore;
  private final EquivocationEvidenceStore equivocationEvidenceStore;
  private final EquivocationEvidenceVerifier equivocationEvidenceVerifier;
  private final Set<Bytes32> submittedEvidenceIds = ConcurrentHashMap.newKeySet();

  public ReputationContractUpdateService(
      final Blockchain blockchain,
      final ValidatorProvider validatorProvider,
      final Address localAddress,
      final Address contractAddress,
      final ReputationContractTransactionSender transactionSender,
      final BftBlockInterface bftBlockInterface,
      final OnlineValidatorTracker onlineValidatorTracker,
      final SelectedCommitteeStore selectedCommitteeStore) {
    this(
        blockchain,
        validatorProvider,
        localAddress,
        contractAddress,
        transactionSender,
        bftBlockInterface,
        onlineValidatorTracker,
        selectedCommitteeStore,
        new EquivocationEvidenceStore(),
        new EquivocationEvidenceVerifier());
  }

  public ReputationContractUpdateService(
      final Blockchain blockchain,
      final ValidatorProvider validatorProvider,
      final Address localAddress,
      final Address contractAddress,
      final ReputationContractTransactionSender transactionSender,
      final BftBlockInterface bftBlockInterface,
      final OnlineValidatorTracker onlineValidatorTracker,
      final SelectedCommitteeStore selectedCommitteeStore,
      final EquivocationEvidenceStore equivocationEvidenceStore) {
    this(
        blockchain,
        validatorProvider,
        localAddress,
        contractAddress,
        transactionSender,
        bftBlockInterface,
        onlineValidatorTracker,
        selectedCommitteeStore,
        equivocationEvidenceStore,
        new EquivocationEvidenceVerifier());
  }

  public ReputationContractUpdateService(
      final Blockchain blockchain,
      final ValidatorProvider validatorProvider,
      final Address localAddress,
      final Address contractAddress,
      final ReputationContractTransactionSender transactionSender,
      final BftBlockInterface bftBlockInterface,
      final OnlineValidatorTracker onlineValidatorTracker,
      final SelectedCommitteeStore selectedCommitteeStore,
      final EquivocationEvidenceStore equivocationEvidenceStore,
      final EquivocationEvidenceVerifier equivocationEvidenceVerifier) {
    this.blockchain = blockchain;
    this.validatorProvider = validatorProvider;
    this.localAddress = localAddress;
    this.contractAddress = contractAddress;
    this.transactionSender = transactionSender;
    this.bftBlockInterface = bftBlockInterface;
    this.onlineValidatorTracker = onlineValidatorTracker;
    this.selectedCommitteeStore = selectedCommitteeStore;
    this.equivocationEvidenceStore =
        Objects.requireNonNull(
            equivocationEvidenceStore, "equivocationEvidenceStore must not be null");
    this.equivocationEvidenceVerifier =
        Objects.requireNonNull(
            equivocationEvidenceVerifier, "equivocationEvidenceVerifier must not be null");
  }

  public void onFinalizedBlock(final BlockHeader blockHeader) {

    // if (blockHeader.getNumber() % 10 != 0) {
    //   return;
    // }

    final Address proposer = proposerForBlock(blockHeader);

    LOG.info("Block {} proposer={}, local={}", blockHeader.getNumber(), proposer, localAddress);

    if (!localAddress.equals(proposer)) {
      return;
    }

    final Collection<Address> observedValidators = bftBlockInterface.validatorsInBlock(blockHeader);

    final Collection<Address> successfulValidators = bftBlockInterface.getCommitters(blockHeader);

    final Collection<Address> onlineValidators =
        onlineValidatorTracker.getOnlineValidators(blockHeader.getNumber());

    final List<Address> storedCommittee = selectedCommitteeStore.get(blockHeader.getNumber());

    final Collection<Address> selectedValidators =
        storedCommittee.isEmpty() ? observedValidators : storedCommittee;

    final Collection<Address> failedValidators =
        selectedValidators.stream()
            .filter(validator -> !successfulValidators.contains(validator))
            .toList();

    LOG.info(
        "Block {} online validators from tracker: {}", blockHeader.getNumber(), onlineValidators);
    LOG.info(
        "Local node {} is proposer for finalized block {}. Preparing reputation update to contract {} for {} validators.",
        localAddress,
        blockHeader.getNumber(),
        contractAddress,
        observedValidators.size());

    LOG.info("Observed validators: {}", observedValidators);
    LOG.info("Committers: {}", successfulValidators);
    LOG.info("Failed validators: {}", failedValidators);

    transactionSender.prepareRecordFinalizedBlockTransaction(
        contractAddress,
        blockHeader.getNumber(),
        onlineValidators,
        observedValidators,
        successfulValidators,
        failedValidators);

    selectedCommitteeStore.remove(blockHeader.getNumber());
    onlineValidatorTracker.clear(blockHeader.getNumber());

    submitPendingEquivocationEvidence();
  }

  /**
   * Submits any unsubmitted, cryptographically verified PREPARE equivocation evidence from {@link
   * EquivocationEvidenceStore} to the reputation contract. Successfully submitted evidence IDs are
   * tracked to avoid duplicate submissions, while failed submissions remain retryable.
   *
   * @return number of evidence transactions accepted for submission in this pass
   */
  public int submitPendingEquivocationEvidence() {
    int submittedCount = 0;
    for (final VerifiedPrepareEquivocation candidate : equivocationEvidenceStore.getAll()) {
      if (candidate == null) {
        continue;
      }
      final Optional<VerifiedPrepareEquivocation> verified =
          equivocationEvidenceVerifier.verify(
              candidate.firstPrepare(), candidate.secondPrepare());
      if (verified.isEmpty() || !verified.get().author().equals(candidate.author())) {
        LOG.debug(
            "Skipping unverified equivocation evidence for claimed author={}",
            candidate.author());
        continue;
      }

      final VerifiedPrepareEquivocation evidence = verified.get();
      final CanonicalEvidence canonical = canonicalize(evidence);
      if (submittedEvidenceIds.contains(canonical.evidenceId())) {
        continue;
      }

      final long blockHeight = evidence.roundIdentifier().getSequenceNumber();
      final int roundNumber = evidence.roundIdentifier().getRoundNumber();
      final boolean submitted =
          transactionSender.submitEquivocationEvidenceTransaction(
              contractAddress,
              evidence.author(),
              canonical.evidenceId(),
              blockHeight,
              roundNumber,
              canonical.firstPrepareRlp(),
              canonical.secondPrepareRlp());

      if (submitted) {
        submittedEvidenceIds.add(canonical.evidenceId());
        submittedCount++;
      }
    }
    return submittedCount;
  }

  /**
   * Computes a deterministic, order-independent {@code bytes32} identifier for verified PREPARE
   * equivocation evidence by canonicalizing both original signed RLP-encoded PREPARE messages.
   *
   * @param evidence verified equivocation evidence
   * @return deterministic evidence identifier
   */
  public static Bytes32 computeEvidenceId(final VerifiedPrepareEquivocation evidence) {
    Objects.requireNonNull(evidence, "evidence must not be null");
    return canonicalize(evidence).evidenceId();
  }

  private static CanonicalEvidence canonicalize(final VerifiedPrepareEquivocation evidence) {
    final Bytes encodedFirst = evidence.firstPrepare().encode();
    final Bytes encodedSecond = evidence.secondPrepare().encode();
    final boolean firstOrdered = encodedFirst.compareTo(encodedSecond) <= 0;
    final Bytes canonicalFirst = firstOrdered ? encodedFirst : encodedSecond;
    final Bytes canonicalSecond = firstOrdered ? encodedSecond : encodedFirst;

    final long blockHeight = evidence.roundIdentifier().getSequenceNumber();
    final int roundNumber = evidence.roundIdentifier().getRoundNumber();
    final Bytes32 evidenceId =
        Bytes32.wrap(
            Hash.hash(
                    Bytes.concatenate(
                        evidence.author().getBytes(),
                        Bytes.ofUnsignedLong(blockHeight),
                        Bytes.ofUnsignedLong(roundNumber),
                        Hash.hash(canonicalFirst).getBytes(),
                        Hash.hash(canonicalSecond).getBytes()))
                .getBytes());
    return new CanonicalEvidence(evidenceId, canonicalFirst, canonicalSecond);
  }

  private record CanonicalEvidence(
      Bytes32 evidenceId, Bytes firstPrepareRlp, Bytes secondPrepareRlp) {}

  private Address proposerForBlock(final BlockHeader blockHeader) {
    final long sequenceNumber = blockHeader.getNumber();
    final long parentBlockNumber = sequenceNumber - 1;

    final Collection<Address> validators =
        blockchain
            .getBlockHeader(parentBlockNumber)
            .map(validatorProvider::getValidatorsAfterBlock)
            .orElseGet(() -> validatorProvider.getValidatorsAtHead());

    final List<Address> committee = new ArrayList<>(validators);
    committee.sort(Address::compareTo);

    if (committee.isEmpty()) {
      throw new IllegalStateException("Reputation committee cannot be empty");
    }

    final int index = Math.floorMod((int) sequenceNumber, committee.size());
    return committee.get(index);
  }
}
