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
package org.hyperledger.besu.consensus.qbft.core.payload;

import org.hyperledger.besu.consensus.common.bft.ConsensusRoundIdentifier;
import org.hyperledger.besu.consensus.common.bft.payload.SignedData;
import org.hyperledger.besu.consensus.qbft.core.messagedata.QbftV1;
import org.hyperledger.besu.consensus.qbft.core.messagewrappers.Prepare;
import org.hyperledger.besu.crypto.SECPSignature;
import org.hyperledger.besu.crypto.SignatureAlgorithmFactory;
import org.hyperledger.besu.ethereum.rlp.RLPInput;
import org.hyperledger.besu.ethereum.rlp.RLPOutput;

import java.util.Objects;
import java.util.StringJoiner;

/**
 * Payload carrying two conflicting signed {@link Prepare} messages as cryptographic equivocation
 * evidence for a given {@link ConsensusRoundIdentifier}.
 */
public class PrepareEquivocationEvidencePayload extends QbftPayload {

  private static final int TYPE = QbftV1.PREPARE_EQUIVOCATION_EVIDENCE;

  private final ConsensusRoundIdentifier roundIdentifier;
  private final Prepare firstPrepare;
  private final Prepare secondPrepare;

  /**
   * Creates a PREPARE equivocation evidence payload.
   *
   * @param roundIdentifier the target block height and round
   * @param firstPrepare the first original signed Prepare message
   * @param secondPrepare the second original signed Prepare message with a conflicting digest
   */
  public PrepareEquivocationEvidencePayload(
      final ConsensusRoundIdentifier roundIdentifier,
      final Prepare firstPrepare,
      final Prepare secondPrepare) {
    if (roundIdentifier == null) {
      throw new IllegalArgumentException("Round identifier cannot be null");
    }
    if (firstPrepare == null || secondPrepare == null) {
      throw new IllegalArgumentException("Prepare messages cannot be null");
    }
    this.roundIdentifier = roundIdentifier;
    this.firstPrepare = firstPrepare;
    this.secondPrepare = secondPrepare;
  }

  /**
   * Decodes a {@link PrepareEquivocationEvidencePayload} from RLP input.
   *
   * @param rlpInput the RLP input
   * @return the decoded payload
   */
  public static PrepareEquivocationEvidencePayload readFrom(final RLPInput rlpInput) {
    rlpInput.enterList();
    final ConsensusRoundIdentifier roundIdentifier = readConsensusRound(rlpInput);
    final Prepare firstPrepare = readSignedPrepare(rlpInput);
    final Prepare secondPrepare = readSignedPrepare(rlpInput);
    rlpInput.leaveList();
    return new PrepareEquivocationEvidencePayload(roundIdentifier, firstPrepare, secondPrepare);
  }

  private static Prepare readSignedPrepare(final RLPInput rlpInput) {
    rlpInput.enterList();
    final PreparePayload payload = PreparePayload.readFrom(rlpInput);
    final SECPSignature signature =
        rlpInput.readBytes(SignatureAlgorithmFactory.getInstance()::decodeSignature);
    rlpInput.leaveList();
    return new Prepare(SignedData.create(payload, signature));
  }

  @Override
  public void writeTo(final RLPOutput rlpOutput) {
    rlpOutput.startList();
    writeConsensusRound(rlpOutput);
    firstPrepare.getSignedPayload().writeTo(rlpOutput);
    secondPrepare.getSignedPayload().writeTo(rlpOutput);
    rlpOutput.endList();
  }

  @Override
  public int getMessageType() {
    return TYPE;
  }

  @Override
  public ConsensusRoundIdentifier getRoundIdentifier() {
    return roundIdentifier;
  }

  /**
   * Gets the first original signed Prepare message.
   *
   * @return the first Prepare
   */
  public Prepare getFirstPrepare() {
    return firstPrepare;
  }

  /**
   * Gets the second original signed Prepare message.
   *
   * @return the second Prepare
   */
  public Prepare getSecondPrepare() {
    return secondPrepare;
  }

  @Override
  public boolean equals(final Object o) {
    if (this == o) {
      return true;
    }
    if (o == null || getClass() != o.getClass()) {
      return false;
    }
    final PrepareEquivocationEvidencePayload that = (PrepareEquivocationEvidencePayload) o;
    return Objects.equals(roundIdentifier, that.roundIdentifier)
        && Objects.equals(firstPrepare, that.firstPrepare)
        && Objects.equals(secondPrepare, that.secondPrepare);
  }

  @Override
  public int hashCode() {
    return Objects.hash(roundIdentifier, firstPrepare, secondPrepare);
  }

  @Override
  public String toString() {
    return new StringJoiner(
            ", ", PrepareEquivocationEvidencePayload.class.getSimpleName() + "[", "]")
        .add("roundIdentifier=" + roundIdentifier)
        .add("firstPrepare=" + firstPrepare)
        .add("secondPrepare=" + secondPrepare)
        .toString();
  }
}
