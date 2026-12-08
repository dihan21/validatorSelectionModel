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
package org.hyperledger.besu.consensus.qbft.core.statemachine;

import org.hyperledger.besu.consensus.common.bft.ConsensusRoundIdentifier;
import org.hyperledger.besu.consensus.common.bft.SizeLimitedMap;
import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceVerifier.VerifiedPrepareEquivocation;
import org.hyperledger.besu.datatypes.Address;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Node-scoped, bounded, thread-safe store for verified {@link VerifiedPrepareEquivocation}
 * evidence. Preserves evidence across round transitions and block-height advances.
 */
public class EquivocationEvidenceStore {

  /** Default maximum number of verified equivocation records retained in memory. */
  public static final int DEFAULT_MAX_ENTRIES = 1024;

  /**
   * Composite key identifying at most one stored equivocation record per validator per round.
   *
   * @param roundIdentifier the target block height and round
   * @param author the offending validator address
   */
  public record EvidenceKey(ConsensusRoundIdentifier roundIdentifier, Address author) {}

  private final int maxEntries;
  private final Map<EvidenceKey, VerifiedPrepareEquivocation> evidenceByKey;

  /** Instantiates a new {@link EquivocationEvidenceStore} with {@link #DEFAULT_MAX_ENTRIES}. */
  public EquivocationEvidenceStore() {
    this(DEFAULT_MAX_ENTRIES);
  }

  /**
   * Instantiates a new {@link EquivocationEvidenceStore} with an explicit capacity bound.
   *
   * @param maxEntries maximum number of evidence entries retained (must be positive)
   */
  public EquivocationEvidenceStore(final int maxEntries) {
    if (maxEntries <= 0) {
      throw new IllegalArgumentException("maxEntries must be positive");
    }
    this.maxEntries = maxEntries;
    this.evidenceByKey = new SizeLimitedMap<>(maxEntries);
  }

  /**
   * Stores verified equivocation evidence if no record already exists for the same {@code
   * (roundIdentifier, author)}. When capacity exceeds {@code maxEntries}, the oldest inserted entry
   * is evicted FIFO.
   *
   * @param evidence the verified equivocation evidence
   * @return {@code true} if newly stored, {@code false} if already present for that key
   */
  public synchronized boolean store(final VerifiedPrepareEquivocation evidence) {
    Objects.requireNonNull(evidence, "evidence must not be null");
    final EvidenceKey key = new EvidenceKey(evidence.roundIdentifier(), evidence.author());
    if (evidenceByKey.containsKey(key)) {
      return false;
    }
    evidenceByKey.put(key, evidence);
    return true;
  }

  /**
   * Retrieves stored equivocation evidence for a specific round and author.
   *
   * @param roundIdentifier the round identifier
   * @param author the validator address
   * @return the stored evidence, or empty if not present
   */
  public synchronized Optional<VerifiedPrepareEquivocation> get(
      final ConsensusRoundIdentifier roundIdentifier, final Address author) {
    Objects.requireNonNull(roundIdentifier, "roundIdentifier must not be null");
    Objects.requireNonNull(author, "author must not be null");
    return Optional.ofNullable(evidenceByKey.get(new EvidenceKey(roundIdentifier, author)));
  }

  /**
   * Returns an immutable snapshot of all retained equivocation evidence.
   *
   * @return immutable list of stored evidence
   */
  public synchronized List<VerifiedPrepareEquivocation> getAll() {
    return List.copyOf(evidenceByKey.values());
  }

  /**
   * Returns all retained equivocation evidence for a given block height.
   *
   * @param blockHeight the target block height
   * @return immutable list of matching evidence
   */
  public synchronized List<VerifiedPrepareEquivocation> getForHeight(final long blockHeight) {
    return evidenceByKey.values().stream()
        .filter(e -> e.roundIdentifier().getSequenceNumber() == blockHeight)
        .toList();
  }

  /**
   * Returns all retained equivocation evidence for a given validator address.
   *
   * @param author the validator address
   * @return immutable list of matching evidence
   */
  public synchronized List<VerifiedPrepareEquivocation> getForAuthor(final Address author) {
    Objects.requireNonNull(author, "author must not be null");
    return evidenceByKey.values().stream().filter(e -> e.author().equals(author)).toList();
  }

  /**
   * Gets the number of retained evidence entries.
   *
   * @return current entry count
   */
  public synchronized int size() {
    return evidenceByKey.size();
  }

  /**
   * Gets the maximum capacity of this store.
   *
   * @return maximum entry count
   */
  public int getMaxEntries() {
    return maxEntries;
  }
}
