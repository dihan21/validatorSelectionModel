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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.hyperledger.besu.consensus.common.bft.ConsensusRoundIdentifier;
import org.hyperledger.besu.consensus.qbft.core.messagewrappers.Prepare;
import org.hyperledger.besu.consensus.qbft.core.payload.MessageFactory;
import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceVerifier;
import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceVerifier.VerifiedPrepareEquivocation;
import org.hyperledger.besu.consensus.qbft.core.types.QbftBlockCodec;
import org.hyperledger.besu.consensus.qbft.validator.ConsensusConfirmedEquivocationProvider.ConfirmedEquivocation;
import org.hyperledger.besu.consensus.qbft.validator.vrf.InMemoryVrfAnnouncementStore;
import org.hyperledger.besu.consensus.qbft.validator.vrf.P256TaiVrfService;
import org.hyperledger.besu.consensus.qbft.validator.vrf.VrfAnnouncementStore;
import org.hyperledger.besu.consensus.qbft.validator.vrf.VrfProof;
import org.hyperledger.besu.cryptoservices.NodeKey;
import org.hyperledger.besu.cryptoservices.NodeKeyUtils;
import org.hyperledger.besu.datatypes.Address;
import org.hyperledger.besu.datatypes.Hash;
import org.hyperledger.besu.ethereum.core.BlockHeader;
import org.hyperledger.besu.ethereum.core.Util;

import java.util.List;
import java.util.Optional;

import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

public class TemporaryEquivocationExclusionPolicyTest {

  private final ConsensusRoundIdentifier roundId = new ConsensusRoundIdentifier(5, 0);
  private final Hash digestA = Hash.fromHexStringLenient("0x01");
  private final Hash digestB = Hash.fromHexStringLenient("0x02");

  private Address validator1;
  private Address validator2;
  private Address validator3;
  private Address validator4;
  private MessageFactory factory1;
  private MessageFactory factory2;
  private TemporaryEquivocationExclusionPolicy policy;

  @BeforeEach
  public void setUp() {
    final QbftBlockCodec blockEncoder = mock(QbftBlockCodec.class);
    final NodeKey key1 = NodeKeyUtils.generate();
    final NodeKey key2 = NodeKeyUtils.generate();
    final NodeKey key3 = NodeKeyUtils.generate();
    final NodeKey key4 = NodeKeyUtils.generate();
    validator1 = Util.publicKeyToAddress(key1.getPublicKey());
    validator2 = Util.publicKeyToAddress(key2.getPublicKey());
    validator3 = Util.publicKeyToAddress(key3.getPublicKey());
    validator4 = Util.publicKeyToAddress(key4.getPublicKey());
    factory1 = new MessageFactory(key1, blockEncoder);
    factory2 = new MessageFactory(key2, blockEncoder);
    policy = new TemporaryEquivocationExclusionPolicy();
  }

  @Test
  public void excludesProvenEquivocatorForTwoCyclesAndRestoresEligibilityAfterExpiry() {
    final ConfirmedEquivocation confirmed = createConfirmedEquivocation(factory1, 10L);
    final List<Address> candidates = List.of(validator1, validator2, validator3, validator4);

    // Before activation cycle
    assertThat(policy.filterEligibleCandidates(candidates, List.of(confirmed), 9L))
        .containsExactlyElementsOf(candidates);

    // Excluded for 2 consecutive selection cycles: 10 and 11
    assertThat(policy.filterEligibleCandidates(candidates, List.of(confirmed), 10L))
        .containsExactly(validator2, validator3, validator4);
    assertThat(policy.filterEligibleCandidates(candidates, List.of(confirmed), 11L))
        .containsExactly(validator2, validator3, validator4);

    // Automatically restored after 2-cycle penalty expires
    assertThat(policy.filterEligibleCandidates(candidates, List.of(confirmed), 12L))
        .containsExactlyElementsOf(candidates);
    assertThat(policy.filterEligibleCandidates(candidates, List.of(confirmed), 13L))
        .containsExactlyElementsOf(candidates);
  }

  @Test
  public void keepsAllCandidatesForNormalSelectionWithoutEvidence() {
    final List<Address> candidates = List.of(validator1, validator2, validator3, validator4);

    assertThat(policy.filterEligibleCandidates(candidates, List.of(), 10L))
        .containsExactlyElementsOf(candidates);
    assertThat(policy.filterEligibleCandidates(candidates, null, 10L))
        .containsExactlyElementsOf(candidates);
  }

  @Test
  public void neverExcludesValidatorBasedOnUnverifiedOrInvalidAccusation() {
    final List<Address> candidates = List.of(validator1, validator2, validator3, validator4);

    final Prepare prepareA = factory1.createPrepare(roundId, digestA);
    final Prepare prepareSameDigest = factory1.createPrepare(roundId, digestA);
    final Prepare prepareOtherAuthor = factory2.createPrepare(roundId, digestB);
    final Prepare prepareOtherRound =
        factory1.createPrepare(new ConsensusRoundIdentifier(5, 1), digestB);

    assertThat(policy.verifyAndConfirm(prepareA, prepareSameDigest, 10L)).isEmpty();
    assertThat(policy.verifyAndConfirm(prepareA, prepareOtherAuthor, 10L)).isEmpty();
    assertThat(policy.verifyAndConfirm(prepareA, prepareOtherRound, 10L)).isEmpty();

    // Even if an unverified/forged ConfirmedEquivocation is injected directly, policy rejects it
    final VerifiedPrepareEquivocation forgedClaim =
        new VerifiedPrepareEquivocation(roundId, validator2, prepareA, prepareSameDigest);
    final ConfirmedEquivocation unverifiedRecord = new ConfirmedEquivocation(forgedClaim, 10L);

    assertThat(policy.filterEligibleCandidates(candidates, List.of(unverifiedRecord), 10L))
        .containsExactlyElementsOf(candidates);

    // Also reject valid pair when claimed author does not match recovered signer
    final Prepare validSecond = factory1.createPrepare(roundId, digestB);
    final VerifiedPrepareEquivocation mismatchedAuthorClaim =
        new VerifiedPrepareEquivocation(roundId, validator2, prepareA, validSecond);
    assertThat(
            policy.filterEligibleCandidates(
                candidates, List.of(new ConfirmedEquivocation(mismatchedAuthorClaim, 10L)), 10L))
        .containsExactlyElementsOf(candidates);
  }

  @Test
  public void preservesMinimumValidatorAndQuorumRequirements() {
    final ConfirmedEquivocation equivocator1 = createConfirmedEquivocation(factory1, 10L);
    final ConfirmedEquivocation equivocator2 = createConfirmedEquivocation(factory2, 10L);

    // 3 candidates is already at minimum floor (3); excluding 1 would leave 2 -> skip exclusion
    final List<Address> minimumPool = List.of(validator1, validator2, validator3);
    assertThat(policy.filterEligibleCandidates(minimumPool, List.of(equivocator1), 10L))
        .containsExactlyElementsOf(minimumPool);

    // 4 candidates with 2 equivocators would leave 2 (< 3) -> skip exclusion to preserve quorum
    final List<Address> fourPool = List.of(validator1, validator2, validator3, validator4);
    assertThat(
            policy.filterEligibleCandidates(fourPool, List.of(equivocator1, equivocator2), 10L))
        .containsExactlyElementsOf(fourPool);
  }

  @Test
  public void weightedValidatorSelectorExcludesProvenEquivocatorDuringActivePenaltyWindow() {
    final ConfirmedEquivocation confirmed = createConfirmedEquivocation(factory1, 10L);
    final ConsensusConfirmedEquivocationProvider provider = cycle -> List.of(confirmed);

    final ReputationSelectionConfig config = new ReputationSelectionConfig();
    final ReputationScoreCalculator scoreCalculator = mock(ReputationScoreCalculator.class);
    when(scoreCalculator.calculateScore(any(), any())).thenReturn(0.8);
    when(scoreCalculator.passesThresholds(any(), any(), any())).thenReturn(true);

    final P256TaiVrfService vrfService = mock(P256TaiVrfService.class);
    when(vrfService.getLocalValidator()).thenReturn(validator2);
    when(vrfService.getCompressedPublicKey()).thenReturn(Bytes.fromHexString("0x03"));
    when(vrfService.generate(any()))
        .thenReturn(
            new VrfProof(validator2, Bytes.fromHexString("0x01"), Bytes.fromHexString("0x02")));
    when(vrfService.verify(any(), any(), any())).thenReturn(true);

    final VrfAnnouncementStore vrfStore = new InMemoryVrfAnnouncementStore();
    final SelectedCommitteeStore committeeStore = new SelectedCommitteeStore();

    final WeightedValidatorSelector selector =
        new WeightedValidatorSelector(
            config, scoreCalculator, vrfService, vrfStore, committeeStore, provider, policy);

    final List<Address> candidates = List.of(validator1, validator2, validator3, validator4);

    // Parent block 9 -> selectionCycle 10 (excluded)
    final List<Address> cycle10 = selector.selectValidators(candidates, mockParentHeader(9L));
    assertThat(cycle10).doesNotContain(validator1).hasSize(3);

    // Parent block 10 -> selectionCycle 11 (excluded)
    final List<Address> cycle11 = selector.selectValidators(candidates, mockParentHeader(10L));
    assertThat(cycle11).doesNotContain(validator1).hasSize(3);

    // Parent block 11 -> selectionCycle 12 (penalty expired; validator1 eligible again)
    final List<Address> cycle12 = selector.selectValidators(candidates, mockParentHeader(11L));
    assertThat(cycle12).containsExactlyInAnyOrderElementsOf(candidates);
  }

  private ConfirmedEquivocation createConfirmedEquivocation(
      final MessageFactory factory, final long activationCycle) {
    final Prepare first = factory.createPrepare(roundId, digestA);
    final Prepare second = factory.createPrepare(roundId, digestB);
    final Optional<ConfirmedEquivocation> confirmed =
        new TemporaryEquivocationExclusionPolicy(
                new EquivocationEvidenceVerifier(), 2, 3)
            .verifyAndConfirm(first, second, activationCycle);
    assertThat(confirmed).isPresent();
    return confirmed.get();
  }

  private static BlockHeader mockParentHeader(final long number) {
    final BlockHeader header = mock(BlockHeader.class);
    when(header.getNumber()).thenReturn(number);
    when(header.getHash()).thenReturn(Hash.hash(Bytes.ofUnsignedLong(number + 100)));
    return header;
  }
}
