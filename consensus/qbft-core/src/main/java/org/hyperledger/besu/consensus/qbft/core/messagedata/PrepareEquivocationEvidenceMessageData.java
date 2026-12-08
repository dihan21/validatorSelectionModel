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
package org.hyperledger.besu.consensus.qbft.core.messagedata;

import org.hyperledger.besu.consensus.common.bft.messagedata.AbstractBftMessageData;
import org.hyperledger.besu.consensus.qbft.core.messagewrappers.PrepareEquivocationEvidenceMessage;
import org.hyperledger.besu.ethereum.p2p.rlpx.wire.MessageData;

import org.apache.tuweni.bytes.Bytes;

/** P2P message data for signed PREPARE equivocation evidence. */
public class PrepareEquivocationEvidenceMessageData extends AbstractBftMessageData {

  private static final int MESSAGE_CODE = QbftV1.PREPARE_EQUIVOCATION_EVIDENCE;

  private PrepareEquivocationEvidenceMessageData(final Bytes data) {
    super(data);
  }

  /**
   * Wraps raw {@link MessageData} as {@link PrepareEquivocationEvidenceMessageData}.
   *
   * @param messageData the raw message data
   * @return the typed message data
   */
  public static PrepareEquivocationEvidenceMessageData fromMessageData(
      final MessageData messageData) {
    return fromMessageData(
        messageData,
        MESSAGE_CODE,
        PrepareEquivocationEvidenceMessageData.class,
        PrepareEquivocationEvidenceMessageData::new);
  }

  /**
   * Decodes this message data into a {@link PrepareEquivocationEvidenceMessage}.
   *
   * @return decoded evidence message
   */
  public PrepareEquivocationEvidenceMessage decode() {
    return PrepareEquivocationEvidenceMessage.decode(data);
  }

  /**
   * Creates {@link PrepareEquivocationEvidenceMessageData} from a signed evidence message.
   *
   * @param evidenceMessage the signed evidence message
   * @return encoded message data
   */
  public static PrepareEquivocationEvidenceMessageData create(
      final PrepareEquivocationEvidenceMessage evidenceMessage) {
    return new PrepareEquivocationEvidenceMessageData(evidenceMessage.encode());
  }

  @Override
  public int getCode() {
    return MESSAGE_CODE;
  }
}
