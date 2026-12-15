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

import org.hyperledger.besu.consensus.common.bft.messagewrappers.BftMessage;
import org.hyperledger.besu.consensus.common.bft.payload.SignedData;
import org.hyperledger.besu.consensus.qbft.core.payload.PrepareEquivocationEvidencePayload;
import org.hyperledger.besu.ethereum.rlp.RLP;
import org.hyperledger.besu.ethereum.rlp.RLPInput;

import org.apache.tuweni.bytes.Bytes;

/** Signed QBFT message carrying cryptographic PREPARE equivocation evidence. */
public class PrepareEquivocationEvidenceMessage
    extends BftMessage<PrepareEquivocationEvidencePayload> {

  /**
   * Instantiates a new {@link PrepareEquivocationEvidenceMessage}.
   *
   * @param payload the signed evidence payload
   */
  public PrepareEquivocationEvidenceMessage(
      final SignedData<PrepareEquivocationEvidencePayload> payload) {
    super(payload);
  }

  /**
   * Gets the first original signed Prepare message.
   *
   * @return the first Prepare
   */
  public Prepare getFirstPrepare() {
    return getPayload().getFirstPrepare();
  }

  /**
   * Gets the second original signed Prepare message.
   *
   * @return the second Prepare
   */
  public Prepare getSecondPrepare() {
    return getPayload().getSecondPrepare();
  }

  /**
   * Decodes a signed PREPARE equivocation evidence message.
   *
   * @param data encoded message bytes
   * @return decoded message
   */
  public static PrepareEquivocationEvidenceMessage decode(final Bytes data) {
    final RLPInput rlpInput = RLP.input(data);
    return new PrepareEquivocationEvidenceMessage(
        readPayload(rlpInput, PrepareEquivocationEvidencePayload::readFrom));
  }
}
