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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import org.hyperledger.besu.consensus.common.bft.ConsensusRoundIdentifier;
import org.hyperledger.besu.consensus.qbft.core.messagewrappers.Prepare;
import org.hyperledger.besu.consensus.qbft.core.messagewrappers.PrepareEquivocationEvidenceMessage;
import org.hyperledger.besu.consensus.qbft.core.payload.MessageFactory;
import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceVerifier.VerifiedPrepareEquivocation;
import org.hyperledger.besu.consensus.qbft.core.statemachine.PrepareEquivocationDetector.PrepareConflict;
import org.hyperledger.besu.consensus.qbft.core.types.QbftBlockCodec;
import org.hyperledger.besu.cryptoservices.NodeKeyUtils;
import org.hyperledger.besu.datatypes.Hash;

import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
public class EquivocationEvidenceHandlerTest {

  private final ConsensusRoundIdentifier roundId = new ConsensusRoundIdentifier(3, 0);
  private final Hash digestA = Hash.fromHexStringLenient("0x01");
  private final Hash digestB = Hash.fromHexStringLenient("0x02");

  @Mock private QbftBlockCodec blockEncoder;
  @Mock private Consumer<VerifiedPrepareEquivocation> broadcaster;

  private MessageFactory offenderFactory;
  private MessageFactory relayerFactory;
  private EquivocationEvidenceStore store;
  private EquivocationEvidenceHandler handler;

  @BeforeEach
  public void setup() {
    offenderFactory = new MessageFactory(NodeKeyUtils.generate(), blockEncoder);
    relayerFactory = new MessageFactory(NodeKeyUtils.generate(), blockEncoder);
    store = new EquivocationEvidenceStore();
    handler = new EquivocationEvidenceHandler(new EquivocationEvidenceVerifier(), store, broadcaster);
  }

  @Test
  public void localVerifiedConflictIsStoredAndBroadcastOnce() {
    final Prepare first = offenderFactory.createPrepare(roundId, digestA);
    final Prepare second = offenderFactory.createPrepare(roundId, digestB);
    final PrepareConflict conflict = new PrepareConflict(roundId, first.getAuthor(), first, second);

    handler.accept(conflict);
    handler.accept(conflict);

    assertThat(store.size()).isEqualTo(1);
    verify(broadcaster, times(1)).accept(any());
  }

  @Test
  public void validRemoteEvidenceIsVerifiedStoredAndAcceptedWithoutRebroadcast() {
    final Prepare first = offenderFactory.createPrepare(roundId, digestA);
    final Prepare second = offenderFactory.createPrepare(roundId, digestB);
    final PrepareEquivocationEvidenceMessage message =
        relayerFactory.createPrepareEquivocationEvidence(roundId, first, second);

    assertThat(handler.handle(message)).isTrue();
    assertThat(store.size()).isEqualTo(1);
    assertThat(store.get(roundId, first.getAuthor())).isPresent();
    verify(broadcaster, never()).accept(any());

    // Duplicate remote evidence is ignored safely.
    assertThat(handler.handle(message)).isFalse();
    assertThat(store.size()).isEqualTo(1);
  }

  @Test
  public void invalidRemoteEvidenceIsRejectedAndNotStored() {
    final Prepare first = offenderFactory.createPrepare(roundId, digestA);
    final Prepare sameDigest = offenderFactory.createPrepare(roundId, digestA);
    final Prepare differentAuthor = relayerFactory.createPrepare(roundId, digestB);

    final PrepareEquivocationEvidenceMessage identicalDigestsMsg =
        relayerFactory.createPrepareEquivocationEvidence(roundId, first, sameDigest);
    final PrepareEquivocationEvidenceMessage differentAuthorsMsg =
        relayerFactory.createPrepareEquivocationEvidence(roundId, first, differentAuthor);
    final PrepareEquivocationEvidenceMessage mismatchedEnvelopeRoundMsg =
        relayerFactory.createPrepareEquivocationEvidence(
            new ConsensusRoundIdentifier(99, 0),
            first,
            offenderFactory.createPrepare(roundId, digestB));

    assertThat(handler.handle(identicalDigestsMsg)).isFalse();
    assertThat(handler.handle(differentAuthorsMsg)).isFalse();
    assertThat(handler.handle(mismatchedEnvelopeRoundMsg)).isFalse();
    assertThat(handler.handle(null)).isFalse();
    assertThat(store.size()).isZero();
    verify(broadcaster, never()).accept(any());
  }
}
