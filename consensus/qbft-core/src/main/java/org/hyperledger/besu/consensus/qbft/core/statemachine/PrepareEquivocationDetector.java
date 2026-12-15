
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
import org.hyperledger.besu.consensus.qbft.core.messagewrappers.Prepare;
import org.hyperledger.besu.datatypes.Address;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Detects conflicting {@link Prepare} messages from the same validator within a
 * single {@link
 * ConsensusRoundIdentifier}.
 *
 * <p>
 * This detector assumes its inputs have already been authenticated and
 * authorized by the
 * caller. When an author sends two {@link Prepare} messages with different
 * block digests for the
 * configured height and round, it emits a {@link PrepareConflict} containing
 * both original signed
 * messages. The emitted record is a conflict observation, not an independently
 * verified proof.
 *
 * <p>
 * Observations are stored in a bounded FIFO cache keyed by author
 * ({@link SizeLimitedMap}).
 * While an author entry is retained in the cache, the first observed
 * {@link Prepare} is preserved
 * and at most one conflict is reported for that author. If the cache exceeds
 * {@code
 * maxTrackedAuthors}, the oldest author entry (including its conflict-reported
 * state) is evicted; a
 * later {@link Prepare} from an evicted author is treated as a fresh first
 * observation.
 */
public class PrepareEquivocationDetector {

  /**
   * Default maximum number of distinct authors retained in the bounded
   * observation cache.
   */
  public static final int DEFAULT_MAX_TRACKED_AUTHORS = 256;

  private final ConsensusRoundIdentifier roundIdentifier;
  private final int maxTrackedAuthors;
  private final Map<Address, TrackedPrepare> observedByAuthor;

  /**
   * Conflict record containing the first observed {@link Prepare} and a
   * subsequent conflicting
   * {@link Prepare} from the same author for the same
   * {@link ConsensusRoundIdentifier}.
   *
   * @param roundIdentifier    the scoped height and round
   * @param author             the message author address
   * @param firstPrepare       the first observed signed Prepare message
   * @param conflictingPrepare the subsequent signed Prepare message with a
   *                           different digest
   */
  public record PrepareConflict(
      ConsensusRoundIdentifier roundIdentifier,
      Address author,
      Prepare firstPrepare,
      Prepare conflictingPrepare) {
  }

  private static final class TrackedPrepare {
    private final Prepare firstPrepare;
    private boolean conflictReported;

    private TrackedPrepare(final Prepare firstPrepare) {
      this.firstPrepare = firstPrepare;
    }
  }

  /**
   * Instantiates a new {@link PrepareEquivocationDetector} with the default
   * author cache bound.
   *
   * @param roundIdentifier the height and round this detector is scoped to
   */
  public PrepareEquivocationDetector(final ConsensusRoundIdentifier roundIdentifier) {
    this(roundIdentifier, DEFAULT_MAX_TRACKED_AUTHORS);
  }

  /**
   * Instantiates a new {@link PrepareEquivocationDetector} with an explicit
   * author cache bound.
   *
   * @param roundIdentifier   the height and round this detector is scoped to
   * @param maxTrackedAuthors maximum number of distinct authors retained in the
   *                          cache (must be
   *                          positive)
   */
  public PrepareEquivocationDetector(
      final ConsensusRoundIdentifier roundIdentifier, final int maxTrackedAuthors) {
    this.roundIdentifier = Objects.requireNonNull(roundIdentifier, "roundIdentifier must not be null");
    if (maxTrackedAuthors <= 0) {
      throw new IllegalArgumentException("maxTrackedAuthors must be positive");
    }
    this.maxTrackedAuthors = maxTrackedAuthors;
    this.observedByAuthor = new SizeLimitedMap<>(maxTrackedAuthors);
  }

  /**
   * Observes a {@link Prepare} message and returns a {@link PrepareConflict} if
   * the author has
   * already sent a {@link Prepare} with a different digest for the scoped round.
   *
   * <p>
   * Messages targeting a different height or round are ignored and not cached.
   * Identical
   * retransmissions and separately signed messages with the same digest produce
   * no conflict. Once a
   * conflict has been reported for an author, further conflicting messages from
   * that author are
   * suppressed while the author's entry remains in the bounded cache.
   *
   * @param prepare the authenticated, authorized Prepare message to inspect
   * @return a {@link PrepareConflict} on the first conflicting digest observed
   *         for an author, or
   *         empty otherwise
   */
  public Optional<PrepareConflict> observe(final Prepare prepare) {
    Objects.requireNonNull(prepare, "prepare must not be null");

    if (!roundIdentifier.equals(prepare.getRoundIdentifier())) {
      return Optional.empty();
    }

    final Address author = prepare.getAuthor();
    final TrackedPrepare tracked = observedByAuthor.get(author);
    if (tracked == null) {
      observedByAuthor.put(author, new TrackedPrepare(prepare));
      return Optional.empty();
    }

    if (tracked.firstPrepare.getDigest().equals(prepare.getDigest())) {
      return Optional.empty();
    }

    if (tracked.conflictReported) {
      return Optional.empty();
    }

    tracked.conflictReported = true;
    return Optional.of(new PrepareConflict(roundIdentifier, author, tracked.firstPrepare, prepare));
  }

  /**
   * Gets the scoped round identifier.
   *
   * @return the round identifier
   */
  public ConsensusRoundIdentifier getRoundIdentifier() {
    return roundIdentifier;
  }

  /**
   * Gets the maximum number of authors retained in the bounded cache.
   *
   * @return the cache capacity
   */
  public int getMaxTrackedAuthors() {
    return maxTrackedAuthors;
  }

  /**
   * Gets the number of authors currently retained in the cache.
   *
   * @return the current cache size
   */
  public int getTrackedAuthorCount() {
    return observedByAuthor.size();
  }

  /**
   * Gets the first observed {@link Prepare} currently retained for an author, if
   * present.
   *
   * @param author the author address
   * @return the retained first Prepare, or empty if not in cache
   */
  public Optional<Prepare> getFirstObservedPrepare(final Address author) {
    final TrackedPrepare tracked = observedByAuthor.get(author);
    return tracked == null ? Optional.empty() : Optional.of(tracked.firstPrepare);
  }
}
