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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.hyperledger.besu.consensus.common.bft.ConsensusRoundIdentifier;
import org.hyperledger.besu.consensus.common.bft.payload.SignedData;
import org.hyperledger.besu.consensus.qbft.core.messagewrappers.Prepare;
import org.hyperledger.besu.consensus.qbft.core.payload.MessageFactory;
import org.hyperledger.besu.consensus.qbft.core.payload.PreparePayload;
import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceVerifier.VerifiedPrepareEquivocation;
import org.hyperledger.besu.consensus.qbft.core.statemachine.PrepareEquivocationDetector.PrepareConflict;
import org.hyperledger.besu.consensus.qbft.core.types.QbftBlockCodec;
import org.hyperledger.besu.cryptoservices.NodeKey;
import org.hyperledger.besu.cryptoservices.NodeKeyUtils;
import org.hyperledger.besu.datatypes.Address;
import org.hyperledger.besu.datatypes.Hash;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
public class EquivocationEvidenceVerifierTest {

  private final ConsensusRoundIdentifier roundIdentifier = new ConsensusRoundIdentifier(5, 1);
  private final Hash digestA = Hash.fromHexStringLenient("0x01");
  private final Hash digestB = Hash.fromHexStringLenient("0x02");

  @Mock private QbftBlockCodec blockEncoder;

  private MessageFactory validatorFactory1;
  private MessageFactory validatorFactory2;
  private EquivocationEvidenceVerifier verifier;

  @BeforeEach
  public void setup() {
    final NodeKey key1 = NodeKeyUtils.generate();
    final NodeKey key2 = NodeKeyUtils.generate();
    validatorFactory1 = new MessageFactory(key1, blockEncoder);
    validatorFactory2 = new MessageFactory(key2, blockEncoder);
    verifier = new EquivocationEvidenceVerifier();
  }

  @Test
  public void verifiesValidConflictingPreparesFromSameValidator() {
    final Prepare first = validatorFactory1.createPrepare(roundIdentifier, digestA);
    final Prepare second = validatorFactory1.createPrepare(roundIdentifier, digestB);

    final Optional<VerifiedPrepareEquivocation> verified =
        verifier.verify(new PrepareConflict(roundIdentifier, first.getAuthor(), first, second));

    assertThat(verified).isPresent();
    assertThat(verified.get().author()).isEqualTo(first.getAuthor());
    assertThat(verified.get().roundIdentifier()).isEqualTo(roundIdentifier);
    assertThat(verified.get().firstPrepare()).isSameAs(first);
    assertThat(verified.get().secondPrepare()).isSameAs(second);
  }

  @Test
  public void verifiesValidatorSetMembershipWhenProvided() {
    final Prepare first = validatorFactory1.createPrepare(roundIdentifier, digestA);
    final Prepare second = validatorFactory1.createPrepare(roundIdentifier, digestB);
    final Address otherValidator =
        validatorFactory2.createPrepare(roundIdentifier, digestA).getAuthor();

    assertThat(verifier.verify(first, second, List.of(first.getAuthor(), otherValidator)))
        .isPresent();
    assertThat(verifier.verify(first, second, List.of(otherValidator))).isEmpty();
  }

  @Test
  public void rejectsDifferentAuthors() {
    final Prepare first = validatorFactory1.createPrepare(roundIdentifier, digestA);
    final Prepare second = validatorFactory2.createPrepare(roundIdentifier, digestB);

    assertThat(verifier.verify(first, second)).isEmpty();
  }

  @Test
  public void rejectsDifferentRoundOrHeight() {
    final Prepare first = validatorFactory1.createPrepare(roundIdentifier, digestA);
    final Prepare differentRound =
        validatorFactory1.createPrepare(new ConsensusRoundIdentifier(5, 2), digestB);
    final Prepare differentHeight =
        validatorFactory1.createPrepare(new ConsensusRoundIdentifier(6, 1), digestB);

    assertThat(verifier.verify(first, differentRound)).isEmpty();
    assertThat(verifier.verify(first, differentHeight)).isEmpty();
  }

  @Test
  public void rejectsIdenticalDigests() {
    final Prepare first = validatorFactory1.createPrepare(roundIdentifier, digestA);
    final Prepare second = validatorFactory1.createPrepare(roundIdentifier, digestA);

    assertThat(verifier.verify(first, second)).isEmpty();
  }

  @Test
  public void rejectsSpoofedOrInvalidlyEncodedPrepare() {
    final Prepare first = validatorFactory1.createPrepare(roundIdentifier, digestA);
    final Prepare realSecond = validatorFactory2.createPrepare(roundIdentifier, digestB);

    final Prepare spoofedPrepare = mock(Prepare.class);
    when(spoofedPrepare.encode()).thenReturn(realSecond.encode());
    when(spoofedPrepare.getAuthor()).thenReturn(first.getAuthor());

    assertThat(verifier.verify(first, spoofedPrepare)).isEmpty();

    final Prepare corruptedPrepare = mock(Prepare.class);
    when(corruptedPrepare.encode()).thenReturn(org.apache.tuweni.bytes.Bytes.fromHexString("0x01"));
    assertThat(verifier.verify(first, corruptedPrepare)).isEmpty();
  }

  @Test
  public void rejectsNullInputs() {
    final Prepare first = validatorFactory1.createPrepare(roundIdentifier, digestA);
    assertThat(verifier.verify((PrepareConflict) null)).isEmpty();
    assertThat(verifier.verify(null, first)).isEmpty();
    assertThat(verifier.verify(first, null)).isEmpty();
    assertThat(verifier.verify(first, first, null)).isEmpty();
  }
}
