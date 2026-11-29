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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.hyperledger.besu.consensus.common.bft.ConsensusRoundIdentifier;
import org.hyperledger.besu.consensus.qbft.core.messagewrappers.Prepare;
import org.hyperledger.besu.consensus.qbft.core.payload.MessageFactory;
import org.hyperledger.besu.consensus.qbft.core.statemachine.PrepareEquivocationDetector.PrepareConflict;
import org.hyperledger.besu.consensus.qbft.core.types.QbftBlockCodec;
import org.hyperledger.besu.cryptoservices.NodeKey;
import org.hyperledger.besu.cryptoservices.NodeKeyUtils;
import org.hyperledger.besu.datatypes.Hash;

import java.util.List;
import java.util.Optional;

import com.google.common.collect.Lists;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
public class PrepareEquivocationDetectorTest {

  private final ConsensusRoundIdentifier roundIdentifier = new ConsensusRoundIdentifier(1, 0);
  private final Hash digestA = Hash.fromHexStringLenient("0x01");
  private final Hash digestB = Hash.fromHexStringLenient("0x02");
  private final Hash digestC = Hash.fromHexStringLenient("0x03");

  private final List<MessageFactory> validatorMessageFactories = Lists.newArrayList();

  @Mock private QbftBlockCodec blockEncoder;

  private PrepareEquivocationDetector detector;

  @BeforeEach
  public void setup() {
    for (int i = 0; i < 4; i++) {
      final NodeKey nodeKey = NodeKeyUtils.generate();
      validatorMessageFactories.add(new MessageFactory(nodeKey, blockEncoder));
    }
    detector = new PrepareEquivocationDetector(roundIdentifier);
  }

  @Test
  public void firstObservationProducesNoConflictAndCachesPrepare() {
    final Prepare firstPrepare =
        validatorMessageFactories.get(0).createPrepare(roundIdentifier, digestA);

    final Optional<PrepareConflict> conflict = detector.observe(firstPrepare);

    assertThat(conflict).isEmpty();
    assertThat(detector.getTrackedAuthorCount()).isEqualTo(1);
    assertThat(detector.getFirstObservedPrepare(firstPrepare.getAuthor())).contains(firstPrepare);
  }

  @Test
  public void identicalRetransmissionProducesNoConflict() {
    final Prepare firstPrepare =
        validatorMessageFactories.get(0).createPrepare(roundIdentifier, digestA);

    assertThat(detector.observe(firstPrepare)).isEmpty();
    assertThat(detector.observe(firstPrepare)).isEmpty();
    assertThat(detector.getTrackedAuthorCount()).isEqualTo(1);
  }

  @Test
  public void separatelySignedSameDigestProducesNoConflict() {
    final MessageFactory factory = validatorMessageFactories.get(0);
    final Prepare firstPrepare = factory.createPrepare(roundIdentifier, digestA);
    final Prepare secondSameDigestPrepare = factory.createPrepare(roundIdentifier, digestA);

    assertThat(detector.observe(firstPrepare)).isEmpty();
    assertThat(detector.observe(secondSameDigestPrepare)).isEmpty();
    assertThat(detector.getFirstObservedPrepare(firstPrepare.getAuthor())).contains(firstPrepare);
  }

  @Test
  public void conflictingDigestsFromSameAuthorProducesConflictWithBothOriginalMessages() {
    final MessageFactory factory = validatorMessageFactories.get(0);
    final Prepare firstPrepare = factory.createPrepare(roundIdentifier, digestA);
    final Prepare conflictingPrepare = factory.createPrepare(roundIdentifier, digestB);

    assertThat(detector.observe(firstPrepare)).isEmpty();

    final Optional<PrepareConflict> conflict = detector.observe(conflictingPrepare);
    assertThat(conflict).isPresent();
    assertThat(conflict.get().roundIdentifier()).isEqualTo(roundIdentifier);
    assertThat(conflict.get().author()).isEqualTo(firstPrepare.getAuthor());
    assertThat(conflict.get().firstPrepare()).isSameAs(firstPrepare);
    assertThat(conflict.get().conflictingPrepare()).isSameAs(conflictingPrepare);
    assertThat(conflict.get().firstPrepare().getSignedPayload())
        .isEqualTo(firstPrepare.getSignedPayload());
    assertThat(conflict.get().conflictingPrepare().getSignedPayload())
        .isEqualTo(conflictingPrepare.getSignedPayload());
  }

  @Test
  public void differentAuthorsWithDifferentDigestsProduceNoConflict() {
    final Prepare prepareAuthor0 =
        validatorMessageFactories.get(0).createPrepare(roundIdentifier, digestA);
    final Prepare prepareAuthor1 =
        validatorMessageFactories.get(1).createPrepare(roundIdentifier, digestB);

    assertThat(detector.observe(prepareAuthor0)).isEmpty();
    assertThat(detector.observe(prepareAuthor1)).isEmpty();
    assertThat(detector.getTrackedAuthorCount()).isEqualTo(2);
  }

  @Test
  public void differentHeightMessageIsIgnoredAndNotCached() {
    final ConsensusRoundIdentifier otherHeight = new ConsensusRoundIdentifier(2, 0);
    final Prepare firstInScope =
        validatorMessageFactories.get(0).createPrepare(roundIdentifier, digestA);
    final Prepare differentHeight =
        validatorMessageFactories.get(0).createPrepare(otherHeight, digestB);

    assertThat(detector.observe(differentHeight)).isEmpty();
    assertThat(detector.getTrackedAuthorCount()).isZero();

    assertThat(detector.observe(firstInScope)).isEmpty();
    assertThat(detector.observe(differentHeight)).isEmpty();
    assertThat(detector.getTrackedAuthorCount()).isEqualTo(1);
  }

  @Test
  public void differentRoundMessageIsIgnoredAndNotCached() {
    final ConsensusRoundIdentifier otherRound = new ConsensusRoundIdentifier(1, 1);
    final Prepare firstInScope =
        validatorMessageFactories.get(0).createPrepare(roundIdentifier, digestA);
    final Prepare differentRound =
        validatorMessageFactories.get(0).createPrepare(otherRound, digestB);

    assertThat(detector.observe(differentRound)).isEmpty();
    assertThat(detector.getTrackedAuthorCount()).isZero();

    assertThat(detector.observe(firstInScope)).isEmpty();
    assertThat(detector.observe(differentRound)).isEmpty();
    assertThat(detector.getTrackedAuthorCount()).isEqualTo(1);
  }

  @Test
  public void repeatedConflictFromSameAuthorIsSuppressedWhileRetained() {
    final MessageFactory factory = validatorMessageFactories.get(0);
    final Prepare firstPrepare = factory.createPrepare(roundIdentifier, digestA);
    final Prepare secondPrepare = factory.createPrepare(roundIdentifier, digestB);
    final Prepare thirdPrepare = factory.createPrepare(roundIdentifier, digestC);

    assertThat(detector.observe(firstPrepare)).isEmpty();
    assertThat(detector.observe(secondPrepare)).isPresent();
    assertThat(detector.observe(thirdPrepare)).isEmpty();
  }

  @Test
  public void originalFirstPrepareIsRetainedAcrossSameDigestAndConflictObservations() {
    final MessageFactory factory = validatorMessageFactories.get(0);
    final Prepare firstPrepare = factory.createPrepare(roundIdentifier, digestA);
    final Prepare sameDigestPrepare = factory.createPrepare(roundIdentifier, digestA);
    final Prepare conflictingPrepare = factory.createPrepare(roundIdentifier, digestB);

    assertThat(detector.observe(firstPrepare)).isEmpty();
    assertThat(detector.observe(sameDigestPrepare)).isEmpty();

    final Optional<PrepareConflict> conflict = detector.observe(conflictingPrepare);
    assertThat(conflict).isPresent();
    assertThat(conflict.get().firstPrepare()).isSameAs(firstPrepare);
    assertThat(detector.getFirstObservedPrepare(firstPrepare.getAuthor())).contains(firstPrepare);
  }

  @Test
  public void cacheBoundsEvictsOldestAuthorAndTreatsReobservedAuthorAsFresh() {
    final PrepareEquivocationDetector boundedDetector =
        new PrepareEquivocationDetector(roundIdentifier, 2);

    final Prepare author0PrepareA =
        validatorMessageFactories.get(0).createPrepare(roundIdentifier, digestA);
    final Prepare author1PrepareA =
        validatorMessageFactories.get(1).createPrepare(roundIdentifier, digestA);
    final Prepare author2PrepareA =
        validatorMessageFactories.get(2).createPrepare(roundIdentifier, digestA);
    final Prepare author0PrepareB =
        validatorMessageFactories.get(0).createPrepare(roundIdentifier, digestB);

    assertThat(boundedDetector.observe(author0PrepareA)).isEmpty();
    assertThat(boundedDetector.observe(author1PrepareA)).isEmpty();
    assertThat(boundedDetector.getTrackedAuthorCount()).isEqualTo(2);

    // Adding a 3rd author evicts author 0 (oldest entry in SizeLimitedMap).
    assertThat(boundedDetector.observe(author2PrepareA)).isEmpty();
    assertThat(boundedDetector.getTrackedAuthorCount()).isEqualTo(2);
    assertThat(boundedDetector.getFirstObservedPrepare(author0PrepareA.getAuthor())).isEmpty();
    assertThat(boundedDetector.getFirstObservedPrepare(author1PrepareA.getAuthor()))
        .contains(author1PrepareA);
    assertThat(boundedDetector.getFirstObservedPrepare(author2PrepareA.getAuthor()))
        .contains(author2PrepareA);

    // Author 0 was evicted, so observing digestB now is treated as a fresh first observation.
    assertThat(boundedDetector.observe(author0PrepareB)).isEmpty();
    assertThat(boundedDetector.getFirstObservedPrepare(author0PrepareA.getAuthor()))
        .contains(author0PrepareB);
  }

  @Test
  public void invalidMaxTrackedAuthorsIsRejected() {
    assertThatThrownBy(() -> new PrepareEquivocationDetector(roundIdentifier, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new PrepareEquivocationDetector(roundIdentifier, -1))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
