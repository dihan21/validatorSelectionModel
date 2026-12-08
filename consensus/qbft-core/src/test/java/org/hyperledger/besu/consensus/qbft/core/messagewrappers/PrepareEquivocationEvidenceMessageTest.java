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
package org.hyperledger.besu.consensus.qbft.core.messagewrappers;

import static org.assertj.core.api.Assertions.assertThat;

import org.hyperledger.besu.consensus.common.bft.ConsensusRoundIdentifier;
import org.hyperledger.besu.consensus.common.bft.messagewrappers.BftMessage;
import org.hyperledger.besu.consensus.qbft.core.messagedata.PrepareEquivocationEvidenceMessageData;
import org.hyperledger.besu.consensus.qbft.core.payload.MessageFactory;
import org.hyperledger.besu.consensus.qbft.core.types.QbftBlockCodec;
import org.hyperledger.besu.consensus.qbft.core.types.QbftMessage;
import org.hyperledger.besu.cryptoservices.NodeKeyUtils;
import org.hyperledger.besu.datatypes.Hash;
import org.hyperledger.besu.ethereum.p2p.rlpx.wire.MessageData;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
public class PrepareEquivocationEvidenceMessageTest {

  @Mock private QbftBlockCodec blockEncoder;

  @Test
  public void roundTripsSignedEvidenceThroughMessageDataAndDecoder() {
    final ConsensusRoundIdentifier roundId = new ConsensusRoundIdentifier(4, 1);
    final MessageFactory offenderFactory = new MessageFactory(NodeKeyUtils.generate(), blockEncoder);
    final MessageFactory reporterFactory = new MessageFactory(NodeKeyUtils.generate(), blockEncoder);

    final Prepare firstPrepare =
        offenderFactory.createPrepare(roundId, Hash.fromHexStringLenient("0x01"));
    final Prepare secondPrepare =
        offenderFactory.createPrepare(roundId, Hash.fromHexStringLenient("0x02"));

    final PrepareEquivocationEvidenceMessage original =
        reporterFactory.createPrepareEquivocationEvidence(roundId, firstPrepare, secondPrepare);
    final MessageData wireData = PrepareEquivocationEvidenceMessageData.create(original);

    final BftMessage<?> decoded =
        new QbftMessageDecoder().decode(new TestQbftMessage(wireData), blockEncoder);

    assertThat(decoded).isInstanceOf(PrepareEquivocationEvidenceMessage.class);
    final PrepareEquivocationEvidenceMessage decodedEvidence =
        (PrepareEquivocationEvidenceMessage) decoded;
    assertThat(decodedEvidence.getAuthor()).isEqualTo(original.getAuthor());
    assertThat(decodedEvidence.getRoundIdentifier()).isEqualTo(roundId);
    assertThat(decodedEvidence.getFirstPrepare()).isEqualTo(firstPrepare);
    assertThat(decodedEvidence.getSecondPrepare()).isEqualTo(secondPrepare);
  }

  private record TestQbftMessage(MessageData data) implements QbftMessage {
    @Override
    public MessageData getData() {
      return data;
    }
  }
}
