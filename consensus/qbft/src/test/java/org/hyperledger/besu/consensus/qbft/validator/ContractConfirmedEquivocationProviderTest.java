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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.hyperledger.besu.consensus.common.bft.ConsensusRoundIdentifier;
import org.hyperledger.besu.consensus.qbft.core.messagewrappers.Prepare;
import org.hyperledger.besu.consensus.qbft.core.payload.MessageFactory;
import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceVerifier;
import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceVerifier.VerifiedPrepareEquivocation;
import org.hyperledger.besu.consensus.qbft.core.types.QbftBlockCodec;
import org.hyperledger.besu.consensus.qbft.validator.ConsensusConfirmedEquivocationProvider.ConfirmedEquivocation;
import org.hyperledger.besu.consensus.qbft.validator.ContractConfirmedEquivocationProvider.HistoricalCommitteeProvider;
import org.hyperledger.besu.consensus.qbft.validator.ValidatorContractController.OnChainEquivocationEvidence;
import org.hyperledger.besu.consensus.qbft.validator.vrf.InMemoryVrfAnnouncementStore;
import org.hyperledger.besu.consensus.qbft.validator.vrf.P256TaiVrfService;
import org.hyperledger.besu.consensus.qbft.validator.vrf.VrfProof;
import org.hyperledger.besu.cryptoservices.NodeKey;
import org.hyperledger.besu.cryptoservices.NodeKeyUtils;
import org.hyperledger.besu.datatypes.Address;
import org.hyperledger.besu.datatypes.Hash;
import org.hyperledger.besu.ethereum.core.BlockHeader;
import org.hyperledger.besu.ethereum.core.Transaction;
import org.hyperledger.besu.ethereum.core.Util;
import org.hyperledger.besu.ethereum.mainnet.ValidationResult;
import org.hyperledger.besu.ethereum.processing.TransactionProcessingResult;
import org.hyperledger.besu.ethereum.transaction.TransactionSimulator;
import org.hyperledger.besu.ethereum.transaction.TransactionSimulatorResult;

import java.math.BigInteger;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.datatypes.Bool;
import org.web3j.abi.datatypes.DynamicBytes;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.generated.Uint256;

public class ContractConfirmedEquivocationProviderTest {

  private static final Address CONTRACT_ADDRESS =
      Address.fromHexString("0xA7B7C52bd883D159d87078BD0562481747AbC638");

  private final ConsensusRoundIdentifier roundId = new ConsensusRoundIdentifier(9L, 1);
  private final Hash digestA = Hash.fromHexStringLenient("0x01");
  private final Hash digestB = Hash.fromHexStringLenient("0x02");

  private Address validator1;
  private Address validator2;
  private Address validator3;
  private Address validator4;
  private MessageFactory factory1;
  private EquivocationEvidenceVerifier verifier;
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
    verifier = new EquivocationEvidenceVerifier();
    policy = new TemporaryEquivocationExclusionPolicy();
  }

  @Test
  public void retrievesAndVerifiesValidOnChainEvidenceAcrossTwoCyclesAndExpires() {
    final Prepare prepareA = factory1.createPrepare(roundId, digestA);
    final Prepare prepareB = factory1.createPrepare(roundId, digestB);
    final VerifiedPrepareEquivocation verified = verifier.verify(prepareA, prepareB).orElseThrow();
    final Bytes32 evidenceId = ReputationContractUpdateService.computeEvidenceId(verified);

    final ValidatorContractController controller = mock(ValidatorContractController.class);
    final BlockHeader parentBlock10 = mockParentHeader(10L);
    final BlockHeader parentBlock11 = mockParentHeader(11L);
    final BlockHeader parentBlock12 = mockParentHeader(12L);

    final OnChainEquivocationEvidence onChain =
        new OnChainEquivocationEvidence(
            validator1,
            BigInteger.valueOf(9L),
            BigInteger.ONE,
            BigInteger.TEN,
            BigInteger.valueOf(11L),
            prepareA.encode(),
            prepareB.encode(),
            validator2,
            true);

    for (final BlockHeader header : List.of(parentBlock10, parentBlock11, parentBlock12)) {
      when(controller.getEquivocationCount(header, CONTRACT_ADDRESS)).thenReturn(BigInteger.ONE);
      when(controller.getEquivocationEvidenceIdAt(header, CONTRACT_ADDRESS, BigInteger.ZERO))
          .thenReturn(evidenceId);
      when(controller.getEquivocationEvidence(header, CONTRACT_ADDRESS, evidenceId))
          .thenReturn(onChain);
    }

    final HistoricalCommitteeProvider committeeProvider =
        (parentHeader, height) ->
            height == 9L
                ? Optional.of(List.of(validator1, validator2, validator3, validator4))
                : Optional.empty();
    final ContractConfirmedEquivocationProvider provider =
        new ContractConfirmedEquivocationProvider(
            controller, CONTRACT_ADDRESS, h -> h != null && h.getNumber() > 0, committeeProvider);

    // Before activation cycle
    assertThat(provider.getConfirmedEquivocations(parentBlock10, 10L)).isEmpty();
    // Cycles 11 and 12 active
    assertThat(provider.getConfirmedEquivocations(parentBlock10, 11L)).hasSize(1);
    assertThat(provider.getConfirmedEquivocations(parentBlock11, 12L)).hasSize(1);
    // Cycle 13 expired
    assertThat(provider.getConfirmedEquivocations(parentBlock12, 13L)).isEmpty();
    verify(controller, never()).getExclusionWindow(any(), any(), any(), anyLong());

    // WeightedValidatorSelector end-to-end across 2 active cycles and expiry
    final WeightedValidatorSelector selectorA = createSelector(provider);
    final WeightedValidatorSelector selectorB = createSelector(provider);
    final List<Address> candidates = List.of(validator1, validator2, validator3, validator4);

    // Same parent-block state produces identical exclusion & committee across validators
    final List<Address> cycle11A = selectorA.selectValidators(candidates, parentBlock10);
    final List<Address> cycle11B = selectorB.selectValidators(candidates, parentBlock10);
    assertThat(cycle11A).doesNotContain(validator1).hasSize(3).isEqualTo(cycle11B);

    final List<Address> cycle12 = selectorA.selectValidators(candidates, parentBlock11);
    assertThat(cycle12).doesNotContain(validator1).hasSize(3);

    final List<Address> cycle13 = selectorA.selectValidators(candidates, parentBlock12);
    assertThat(cycle13).containsExactlyInAnyOrderElementsOf(candidates);
  }

  @Test
  public void rejectsInvalidSignedPrepareMessagesAndMismatchedMetadata() {
    final Prepare prepareA = factory1.createPrepare(roundId, digestA);
    final Prepare prepareB = factory1.createPrepare(roundId, digestB);
    final VerifiedPrepareEquivocation valid = verifier.verify(prepareA, prepareB).orElseThrow();
    final Bytes32 validId = ReputationContractUpdateService.computeEvidenceId(valid);

    final BlockHeader parentHeader = mockParentHeader(10L);
    final ValidatorContractController controller = mock(ValidatorContractController.class);
    when(controller.getEquivocationCount(parentHeader, CONTRACT_ADDRESS))
        .thenReturn(BigInteger.valueOf(4));

    final Bytes32 malformedId = Bytes32.leftPad(Bytes.of(1));
    final Bytes32 sameDigestId = Bytes32.leftPad(Bytes.of(2));
    final Bytes32 wrongAuthorId = Bytes32.leftPad(Bytes.of(3));
    final Bytes32 wrongHeightId = Bytes32.leftPad(Bytes.of(4));

    when(controller.getEquivocationEvidenceIdAt(parentHeader, CONTRACT_ADDRESS, BigInteger.ZERO))
        .thenReturn(malformedId);
    when(controller.getEquivocationEvidenceIdAt(parentHeader, CONTRACT_ADDRESS, BigInteger.ONE))
        .thenReturn(sameDigestId);
    when(controller.getEquivocationEvidenceIdAt(
            parentHeader, CONTRACT_ADDRESS, BigInteger.valueOf(2)))
        .thenReturn(wrongAuthorId);
    when(controller.getEquivocationEvidenceIdAt(
            parentHeader, CONTRACT_ADDRESS, BigInteger.valueOf(3)))
        .thenReturn(wrongHeightId);

    // 1. Malformed RLP bytes
    when(controller.getEquivocationEvidence(parentHeader, CONTRACT_ADDRESS, malformedId))
        .thenReturn(
            new OnChainEquivocationEvidence(
                validator1,
                BigInteger.valueOf(9L),
                BigInteger.ONE,
                BigInteger.TEN,
                BigInteger.valueOf(11L),
                Bytes.fromHexString("0xdeadbeef"),
                prepareB.encode(),
                validator2,
                true));

    // 2. Identical PREPARE messages (not equivocation)
    when(controller.getEquivocationEvidence(parentHeader, CONTRACT_ADDRESS, sameDigestId))
        .thenReturn(
            new OnChainEquivocationEvidence(
                validator1,
                BigInteger.valueOf(9L),
                BigInteger.ONE,
                BigInteger.TEN,
                BigInteger.valueOf(11L),
                prepareA.encode(),
                prepareA.encode(),
                validator2,
                true));

    // 3. Valid PREPARE pair but claimed validator does not match signer
    when(controller.getEquivocationEvidence(parentHeader, CONTRACT_ADDRESS, wrongAuthorId))
        .thenReturn(
            new OnChainEquivocationEvidence(
                validator2,
                BigInteger.valueOf(9L),
                BigInteger.ONE,
                BigInteger.TEN,
                BigInteger.valueOf(11L),
                prepareA.encode(),
                prepareB.encode(),
                validator3,
                true));

    // 4. Valid PREPARE pair and signer, but blockHeight metadata mismatches signed PREPARE
    when(controller.getEquivocationEvidence(parentHeader, CONTRACT_ADDRESS, wrongHeightId))
        .thenReturn(
            new OnChainEquivocationEvidence(
                validator1,
                BigInteger.valueOf(999L),
                BigInteger.ONE,
                BigInteger.TEN,
                BigInteger.valueOf(11L),
                prepareA.encode(),
                prepareB.encode(),
                validator2,
                true));

    final HistoricalCommitteeProvider committeeProvider =
        (h, height) -> Optional.of(List.of(validator1, validator2, validator3, validator4));
    final ContractConfirmedEquivocationProvider provider =
        new ContractConfirmedEquivocationProvider(
            controller, CONTRACT_ADDRESS, h -> h != null && h.getNumber() > 0, committeeProvider);
    assertThat(provider.getConfirmedEquivocations(parentHeader, 11L)).isEmpty();

    // Also verify wrong evidenceId is rejected even if validator/height/round match
    final Bytes32 mismatchedId = Bytes32.leftPad(Bytes.of(99));
    assertThat(mismatchedId).isNotEqualTo(validId);
    when(controller.getEquivocationCount(parentHeader, CONTRACT_ADDRESS)).thenReturn(BigInteger.ONE);
    when(controller.getEquivocationEvidenceIdAt(parentHeader, CONTRACT_ADDRESS, BigInteger.ZERO))
        .thenReturn(mismatchedId);
    when(controller.getEquivocationEvidence(parentHeader, CONTRACT_ADDRESS, mismatchedId))
        .thenReturn(
            new OnChainEquivocationEvidence(
                validator1,
                BigInteger.valueOf(9L),
                BigInteger.ONE,
                BigInteger.TEN,
                BigInteger.valueOf(11L),
                prepareA.encode(),
                prepareB.encode(),
                validator2,
                true));
    assertThat(provider.getConfirmedEquivocations(parentHeader, 11L)).isEmpty();
  }

  @Test
  public void deduplicatesDuplicateEntriesAndHandlesEmptyAndFailureSafely() {
    final Prepare prepareA = factory1.createPrepare(roundId, digestA);
    final Prepare prepareB = factory1.createPrepare(roundId, digestB);
    final VerifiedPrepareEquivocation verified = verifier.verify(prepareA, prepareB).orElseThrow();
    final Bytes32 evidenceId = ReputationContractUpdateService.computeEvidenceId(verified);

    final BlockHeader parentHeader = mockParentHeader(10L);
    final ValidatorContractController controller = mock(ValidatorContractController.class);

    // Duplicate evidence ID returned twice -> only one ConfirmedEquivocation
    when(controller.getEquivocationCount(parentHeader, CONTRACT_ADDRESS))
        .thenReturn(BigInteger.TWO);
    when(controller.getEquivocationEvidenceIdAt(parentHeader, CONTRACT_ADDRESS, BigInteger.ZERO))
        .thenReturn(evidenceId);
    when(controller.getEquivocationEvidenceIdAt(parentHeader, CONTRACT_ADDRESS, BigInteger.ONE))
        .thenReturn(evidenceId);
    when(controller.getEquivocationEvidence(parentHeader, CONTRACT_ADDRESS, evidenceId))
        .thenReturn(
            new OnChainEquivocationEvidence(
                validator1,
                BigInteger.valueOf(9L),
                BigInteger.ONE,
                BigInteger.TEN,
                BigInteger.valueOf(11L),
                prepareA.encode(),
                prepareB.encode(),
                validator2,
                true));
    final HistoricalCommitteeProvider committeeProvider =
        (h, height) -> Optional.of(List.of(validator1, validator2, validator3, validator4));
    final ContractConfirmedEquivocationProvider provider =
        new ContractConfirmedEquivocationProvider(
            controller, CONTRACT_ADDRESS, h -> h != null && h.getNumber() > 0, committeeProvider);
    final Collection<ConfirmedEquivocation> deduped =
        provider.getConfirmedEquivocations(parentHeader, 11L);
    assertThat(deduped).hasSize(1);

    // Preserves minimum validator / quorum protection (3-validator floor)
    final WeightedValidatorSelector selector = createSelector(provider);
    final List<Address> threeValidators = List.of(validator1, validator2, validator3);
    assertThat(selector.selectValidators(threeValidators, parentHeader))
        .containsExactlyInAnyOrderElementsOf(threeValidators);

    // Empty evidence -> no exclusion (contract deployed, zero records)
    when(controller.getEquivocationCount(parentHeader, CONTRACT_ADDRESS))
        .thenReturn(BigInteger.ZERO);
    assertThat(provider.getConfirmedEquivocations(parentHeader, 11L)).isEmpty();
    final List<Address> fourValidators = List.of(validator1, validator2, validator3, validator4);
    assertThat(selector.selectValidators(fourValidators, parentHeader))
        .containsExactlyInAnyOrderElementsOf(fourValidators);

    // Contract read failure -> throws IllegalStateException (never fails open with empty list)
    when(controller.getEquivocationCount(parentHeader, CONTRACT_ADDRESS))
        .thenThrow(new IllegalStateException("Contract simulation failed"));
    assertThatThrownBy(() -> provider.getConfirmedEquivocations(parentHeader, 11L))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Failed to query consensus-confirmed equivocation evidence");
    assertThatThrownBy(() -> selector.selectValidators(fourValidators, parentHeader))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Failed to query consensus-confirmed equivocation evidence");
    assertThatThrownBy(() -> provider.getConfirmedEquivocations(11L))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  public void handlesPreDeploymentSafelyAndSkipsInvalidRecordWithoutInvalidatingValidOnes() {
    final Prepare prepareA = factory1.createPrepare(roundId, digestA);
    final Prepare prepareB = factory1.createPrepare(roundId, digestB);
    final VerifiedPrepareEquivocation valid = verifier.verify(prepareA, prepareB).orElseThrow();
    final Bytes32 validId = ReputationContractUpdateService.computeEvidenceId(valid);
    final Bytes32 invalidId = Bytes32.leftPad(Bytes.of(77));

    final ValidatorContractController controller = mock(ValidatorContractController.class);
    final BlockHeader genesisHeader = mockParentHeader(0L);
    final BlockHeader preDeployBlock1 = mockParentHeader(1L);
    final BlockHeader postDeployBlock10 = mockParentHeader(10L);

    final HistoricalCommitteeProvider committeeProvider =
        (h, height) -> Optional.of(List.of(validator1, validator2, validator3, validator4));
    final ContractConfirmedEquivocationProvider provider =
        new ContractConfirmedEquivocationProvider(
            controller, CONTRACT_ADDRESS, header -> header.getNumber() >= 2L, committeeProvider);

    // Pre-deployment / genesis returns empty without querying contract
    assertThat(provider.getConfirmedEquivocations(genesisHeader, 1L)).isEmpty();
    assertThat(provider.getConfirmedEquivocations(preDeployBlock1, 2L)).isEmpty();

    // Post-deployment with 1 invalid record and 1 valid record -> skips invalid, keeps valid
    when(controller.getEquivocationCount(postDeployBlock10, CONTRACT_ADDRESS))
        .thenReturn(BigInteger.TWO);
    when(controller.getEquivocationEvidenceIdAt(postDeployBlock10, CONTRACT_ADDRESS, BigInteger.ZERO))
        .thenReturn(invalidId);
    when(controller.getEquivocationEvidenceIdAt(postDeployBlock10, CONTRACT_ADDRESS, BigInteger.ONE))
        .thenReturn(validId);

    when(controller.getEquivocationEvidence(postDeployBlock10, CONTRACT_ADDRESS, invalidId))
        .thenReturn(
            new OnChainEquivocationEvidence(
                validator2,
                BigInteger.valueOf(9L),
                BigInteger.ONE,
                BigInteger.TEN,
                BigInteger.valueOf(11L),
                Bytes.fromHexString("0xdeadbeef"),
                prepareB.encode(),
                validator3,
                true));
    when(controller.getEquivocationEvidence(postDeployBlock10, CONTRACT_ADDRESS, validId))
        .thenReturn(
            new OnChainEquivocationEvidence(
                validator1,
                BigInteger.valueOf(9L),
                BigInteger.ONE,
                BigInteger.TEN,
                BigInteger.valueOf(11L),
                prepareA.encode(),
                prepareB.encode(),
                validator2,
                true));
    final Collection<ConfirmedEquivocation> confirmed =
        provider.getConfirmedEquivocations(postDeployBlock10, 11L);
    assertThat(confirmed).hasSize(1);
    assertThat(confirmed.iterator().next().evidence().author()).isEqualTo(validator1);
  }

  @Test
  public void decodesAbiResponsesFromTransactionSimulatorUsingExactParentHeader() {
    final Prepare prepareA = factory1.createPrepare(roundId, digestA);
    final Prepare prepareB = factory1.createPrepare(roundId, digestB);
    final VerifiedPrepareEquivocation verified = verifier.verify(prepareA, prepareB).orElseThrow();
    final Bytes32 evidenceId = ReputationContractUpdateService.computeEvidenceId(verified);

    final BlockHeader parentHeader = mockParentHeader(10L);
    final TransactionSimulator simulator = mock(TransactionSimulator.class);
    final ValidatorContractController controller = new ValidatorContractController(simulator);

    stubSimCall(
        simulator,
        parentHeader,
        new Function(
            ValidatorContractController.GET_EQUIVOCATION_COUNT,
            List.of(),
            List.of(new TypeReference<Uint256>() {})),
        Bytes.fromHexString("0x" + encodeSingleUint256(1)));

    final Function idAtFn =
        new Function(
            ValidatorContractController.GET_EQUIVOCATION_EVIDENCE_ID_AT,
            List.of(new Uint256(BigInteger.ZERO)),
            List.of(new TypeReference<org.web3j.abi.datatypes.generated.Bytes32>() {}));
    stubSimCall(simulator, parentHeader, idAtFn, evidenceId);

    final Function getEvFn =
        new Function(
            ValidatorContractController.GET_EQUIVOCATION_EVIDENCE,
            List.of(new org.web3j.abi.datatypes.generated.Bytes32(evidenceId.toArrayUnsafe())),
            List.of());
    final Bytes encodedEvidence =
        Bytes.fromHexString(
            "0x"
                + FunctionEncoder.encodeConstructor(
                    List.of(
                        new org.web3j.abi.datatypes.Address(validator1.toHexString()),
                        new Uint256(BigInteger.valueOf(9L)),
                        new Uint256(BigInteger.ONE),
                        new Uint256(BigInteger.TEN),
                        new Uint256(BigInteger.valueOf(11L)),
                        new DynamicBytes(prepareA.encode().toArrayUnsafe()),
                        new DynamicBytes(prepareB.encode().toArrayUnsafe()),
                        new org.web3j.abi.datatypes.Address(validator2.toHexString()),
                        new Bool(true))));
    stubSimCall(simulator, parentHeader, getEvFn, encodedEvidence);

    final HistoricalCommitteeProvider committeeProvider =
        (h, height) ->
            height == 9L
                ? Optional.of(List.of(validator1, validator2, validator3, validator4))
                : Optional.empty();
    final ContractConfirmedEquivocationProvider provider =
        new ContractConfirmedEquivocationProvider(
            controller, CONTRACT_ADDRESS, h -> h != null && h.getNumber() > 0, committeeProvider);
    final Collection<ConfirmedEquivocation> confirmed =
        provider.getConfirmedEquivocations(parentHeader, 11L);
    assertThat(confirmed).hasSize(1);
    final ConfirmedEquivocation record = confirmed.iterator().next();
    assertThat(record.evidence().author()).isEqualTo(validator1);
    assertThat(record.activationCycle()).isEqualTo(11L);
  }

  @Test
  public void fabricatedEvidenceAfterExpiryDoesNotReactivateOrExtendEarlierValidExclusion() {
    final Prepare prepareA = factory1.createPrepare(roundId, digestA);
    final Prepare prepareB = factory1.createPrepare(roundId, digestB);
    final VerifiedPrepareEquivocation valid = verifier.verify(prepareA, prepareB).orElseThrow();
    final Bytes32 validId = ReputationContractUpdateService.computeEvidenceId(valid);
    final Bytes32 fabricatedId = Bytes32.leftPad(Bytes.of(0x55));

    // Valid evidence included at block 10 -> active cycles 11 and 12, expired at cycle 13.
    // Fabricated evidence submitted at block 14 -> claims activationCycle 15 (cycles 15 and 16).
    final BlockHeader parentBlock14 = mockParentHeader(14L);
    final ValidatorContractController controller = mock(ValidatorContractController.class);
    when(controller.getEquivocationCount(parentBlock14, CONTRACT_ADDRESS))
        .thenReturn(BigInteger.TWO);
    when(controller.getEquivocationEvidenceIdAt(parentBlock14, CONTRACT_ADDRESS, BigInteger.ZERO))
        .thenReturn(validId);
    when(controller.getEquivocationEvidenceIdAt(parentBlock14, CONTRACT_ADDRESS, BigInteger.ONE))
        .thenReturn(fabricatedId);

    when(controller.getEquivocationEvidence(parentBlock14, CONTRACT_ADDRESS, validId))
        .thenReturn(
            new OnChainEquivocationEvidence(
                validator1,
                BigInteger.valueOf(9L),
                BigInteger.ONE,
                BigInteger.TEN,
                BigInteger.valueOf(11L),
                prepareA.encode(),
                prepareB.encode(),
                validator2,
                true));
    when(controller.getEquivocationEvidence(parentBlock14, CONTRACT_ADDRESS, fabricatedId))
        .thenReturn(
            new OnChainEquivocationEvidence(
                validator1,
                BigInteger.valueOf(13L),
                BigInteger.ZERO,
                BigInteger.valueOf(14L),
                BigInteger.valueOf(15L),
                Bytes.fromHexString("0xdeadbeef01"),
                Bytes.fromHexString("0xdeadbeef02"),
                validator3,
                true));

    final HistoricalCommitteeProvider committeeProvider =
        (h, height) -> Optional.of(List.of(validator1, validator2, validator3, validator4));
    final ContractConfirmedEquivocationProvider provider =
        new ContractConfirmedEquivocationProvider(
            controller, CONTRACT_ADDRESS, h -> h != null && h.getNumber() > 0, committeeProvider);

    assertThat(provider.getConfirmedEquivocations(parentBlock14, 15L)).isEmpty();
    final WeightedValidatorSelector selector = createSelector(provider);
    final List<Address> candidates = List.of(validator1, validator2, validator3, validator4);
    assertThat(selector.selectValidators(candidates, parentBlock14))
        .containsExactlyInAnyOrderElementsOf(candidates);
    verify(controller, never()).getExclusionWindow(any(), any(), any(), anyLong());
  }

  @Test
  public void fabricatedEvidenceDuringActiveWindowDoesNotExtendExclusionBeyondTwoCycles() {
    final Prepare prepareA = factory1.createPrepare(roundId, digestA);
    final Prepare prepareB = factory1.createPrepare(roundId, digestB);
    final VerifiedPrepareEquivocation valid = verifier.verify(prepareA, prepareB).orElseThrow();
    final Bytes32 validId = ReputationContractUpdateService.computeEvidenceId(valid);
    final Bytes32 fabricatedId = Bytes32.leftPad(Bytes.of(0x66));

    // Valid evidence included at block 10 -> active cycles 11 and 12 only.
    // Fabricated evidence included at block 11 -> attempts to extend to cycles 12 and 13.
    final BlockHeader parentBlock11 = mockParentHeader(11L);
    final BlockHeader parentBlock12 = mockParentHeader(12L);
    final ValidatorContractController controller = mock(ValidatorContractController.class);

    for (final BlockHeader header : List.of(parentBlock11, parentBlock12)) {
      when(controller.getEquivocationCount(header, CONTRACT_ADDRESS)).thenReturn(BigInteger.TWO);
      when(controller.getEquivocationEvidenceIdAt(header, CONTRACT_ADDRESS, BigInteger.ZERO))
          .thenReturn(validId);
      when(controller.getEquivocationEvidenceIdAt(header, CONTRACT_ADDRESS, BigInteger.ONE))
          .thenReturn(fabricatedId);
      when(controller.getEquivocationEvidence(header, CONTRACT_ADDRESS, validId))
          .thenReturn(
              new OnChainEquivocationEvidence(
                  validator1,
                  BigInteger.valueOf(9L),
                  BigInteger.ONE,
                  BigInteger.TEN,
                  BigInteger.valueOf(11L),
                  prepareA.encode(),
                  prepareB.encode(),
                  validator2,
                  true));
      when(controller.getEquivocationEvidence(header, CONTRACT_ADDRESS, fabricatedId))
          .thenReturn(
              new OnChainEquivocationEvidence(
                  validator1,
                  BigInteger.valueOf(10L),
                  BigInteger.ZERO,
                  BigInteger.valueOf(11L),
                  BigInteger.valueOf(12L),
                  Bytes.fromHexString("0xbad001"),
                  Bytes.fromHexString("0xbad002"),
                  validator3,
                  true));
    }

    final HistoricalCommitteeProvider committeeProvider =
        (h, height) -> Optional.of(List.of(validator1, validator2, validator3, validator4));
    final ContractConfirmedEquivocationProvider provider =
        new ContractConfirmedEquivocationProvider(
            controller, CONTRACT_ADDRESS, h -> h != null && h.getNumber() > 0, committeeProvider);

    // Cycle 12: still within valid record's [11, 13) window -> excluded.
    assertThat(provider.getConfirmedEquivocations(parentBlock11, 12L)).hasSize(1);
    // Cycle 13: valid record expired; fabricated record must NOT extend exclusion.
    assertThat(provider.getConfirmedEquivocations(parentBlock12, 13L)).isEmpty();
  }

  @Test
  public void rejectsValidSignaturesFromNonCommitteeValidatorFutureHeightAndUnavailableCommittee() {
    final Prepare prepareA = factory1.createPrepare(roundId, digestA);
    final Prepare prepareB = factory1.createPrepare(roundId, digestB);
    final VerifiedPrepareEquivocation valid = verifier.verify(prepareA, prepareB).orElseThrow();
    final Bytes32 validId = ReputationContractUpdateService.computeEvidenceId(valid);

    final BlockHeader parentBlock10 = mockParentHeader(10L);
    final ValidatorContractController controller = mock(ValidatorContractController.class);
    when(controller.getEquivocationCount(parentBlock10, CONTRACT_ADDRESS))
        .thenReturn(BigInteger.ONE);
    when(controller.getEquivocationEvidenceIdAt(parentBlock10, CONTRACT_ADDRESS, BigInteger.ZERO))
        .thenReturn(validId);
    when(controller.getEquivocationEvidence(parentBlock10, CONTRACT_ADDRESS, validId))
        .thenReturn(
            new OnChainEquivocationEvidence(
                validator1,
                BigInteger.valueOf(9L),
                BigInteger.ONE,
                BigInteger.TEN,
                BigInteger.valueOf(11L),
                prepareA.encode(),
                prepareB.encode(),
                validator2,
                true));

    // 1. Non-committee validator at offence height 9 (committee only contains validator2..4)
    final ContractConfirmedEquivocationProvider nonCommitteeProvider =
        new ContractConfirmedEquivocationProvider(
            controller,
            CONTRACT_ADDRESS,
            h -> h != null && h.getNumber() > 0,
            (h, height) -> Optional.of(List.of(validator2, validator3, validator4)));
    assertThat(nonCommitteeProvider.getConfirmedEquivocations(parentBlock10, 11L)).isEmpty();

    // 2. Unavailable historical committee information -> refuses evidence safely
    final ContractConfirmedEquivocationProvider unavailableCommitteeProvider =
        new ContractConfirmedEquivocationProvider(
            controller,
            CONTRACT_ADDRESS,
            h -> h != null && h.getNumber() > 0,
            (h, height) -> Optional.empty());
    assertThat(unavailableCommitteeProvider.getConfirmedEquivocations(parentBlock10, 11L))
        .isEmpty();

    // 3. Future-height PREPARE messages (height 15 > inclusionBlock 10 / parentBlock 10)
    final ConsensusRoundIdentifier futureRound = new ConsensusRoundIdentifier(15L, 0);
    final Prepare futureA = factory1.createPrepare(futureRound, digestA);
    final Prepare futureB = factory1.createPrepare(futureRound, digestB);
    final VerifiedPrepareEquivocation futureVerified =
        verifier.verify(futureA, futureB).orElseThrow();
    final Bytes32 futureId = ReputationContractUpdateService.computeEvidenceId(futureVerified);

    when(controller.getEquivocationEvidenceIdAt(parentBlock10, CONTRACT_ADDRESS, BigInteger.ZERO))
        .thenReturn(futureId);
    when(controller.getEquivocationEvidence(parentBlock10, CONTRACT_ADDRESS, futureId))
        .thenReturn(
            new OnChainEquivocationEvidence(
                validator1,
                BigInteger.valueOf(15L),
                BigInteger.ZERO,
                BigInteger.TEN,
                BigInteger.valueOf(11L),
                futureA.encode(),
                futureB.encode(),
                validator2,
                true));

    final ContractConfirmedEquivocationProvider allMemberProvider =
        new ContractConfirmedEquivocationProvider(
            controller,
            CONTRACT_ADDRESS,
            h -> h != null && h.getNumber() > 0,
            (h, height) -> Optional.of(List.of(validator1, validator2, validator3, validator4)));
    assertThat(allMemberProvider.getConfirmedEquivocations(parentBlock10, 11L)).isEmpty();
  }

  @Test
  public void multipleValidPairsForSameOffenceDoNotExtendOrReactivateAndFabricatedBeforeGenuineDoesNotBlock() {
    final Hash digestC = Hash.fromHexStringLenient("0x03");
    final Prepare prepareA = factory1.createPrepare(roundId, digestA);
    final Prepare prepareB = factory1.createPrepare(roundId, digestB);
    final Prepare prepareC = factory1.createPrepare(roundId, digestC);

    final VerifiedPrepareEquivocation pairAB = verifier.verify(prepareA, prepareB).orElseThrow();
    final VerifiedPrepareEquivocation pairAC = verifier.verify(prepareA, prepareC).orElseThrow();
    final Bytes32 idAB = ReputationContractUpdateService.computeEvidenceId(pairAB);
    final Bytes32 idAC = ReputationContractUpdateService.computeEvidenceId(pairAC);
    final Bytes32 fakeId = Bytes32.leftPad(Bytes.of(0x77));
    assertThat(idAB).isNotEqualTo(idAC);

    // Order on-chain:
    // 0: Fabricated evidence for (validator1, 9, 1) at block 9 -> MUST NOT reserve offence slot
    // 1: Genuine pair (A, B) for (validator1, 9, 1) at block 10 -> active cycles 11 and 12 ONLY
    // 2: Second genuine pair (A, C) for SAME offence (validator1, 9, 1) at block 11 -> MUST NOT extend to cycle 13
    final BlockHeader parentBlock10 = mockParentHeader(10L);
    final BlockHeader parentBlock11 = mockParentHeader(11L);
    final BlockHeader parentBlock12 = mockParentHeader(12L);
    final ValidatorContractController controller = mock(ValidatorContractController.class);

    for (final BlockHeader header : List.of(parentBlock10, parentBlock11, parentBlock12)) {
      final int count = header.getNumber() >= 11L ? 3 : 2;
      when(controller.getEquivocationCount(header, CONTRACT_ADDRESS))
          .thenReturn(BigInteger.valueOf(count));
      when(controller.getEquivocationEvidenceIdAt(header, CONTRACT_ADDRESS, BigInteger.ZERO))
          .thenReturn(fakeId);
      when(controller.getEquivocationEvidenceIdAt(header, CONTRACT_ADDRESS, BigInteger.ONE))
          .thenReturn(idAB);
      when(controller.getEquivocationEvidence(header, CONTRACT_ADDRESS, fakeId))
          .thenReturn(
              new OnChainEquivocationEvidence(
                  validator1,
                  BigInteger.valueOf(9L),
                  BigInteger.ONE,
                  BigInteger.valueOf(9L),
                  BigInteger.TEN,
                  Bytes.fromHexString("0xdeadbeef01"),
                  Bytes.fromHexString("0xcafebabe02"),
                  validator1,
                  true));
      when(controller.getEquivocationEvidence(header, CONTRACT_ADDRESS, idAB))
          .thenReturn(
              new OnChainEquivocationEvidence(
                  validator1,
                  BigInteger.valueOf(9L),
                  BigInteger.ONE,
                  BigInteger.TEN,
                  BigInteger.valueOf(11L),
                  prepareA.encode(),
                  prepareB.encode(),
                  validator2,
                  true));
      if (count == 3) {
        when(controller.getEquivocationEvidenceIdAt(
                header, CONTRACT_ADDRESS, BigInteger.TWO))
            .thenReturn(idAC);
        when(controller.getEquivocationEvidence(header, CONTRACT_ADDRESS, idAC))
            .thenReturn(
                new OnChainEquivocationEvidence(
                    validator1,
                    BigInteger.valueOf(9L),
                    BigInteger.ONE,
                    BigInteger.valueOf(11L),
                    BigInteger.valueOf(12L),
                    prepareA.encode(),
                    prepareC.encode(),
                    validator3,
                    true));
      }
    }

    final HistoricalCommitteeProvider committeeProvider =
        (h, height) -> Optional.of(List.of(validator1, validator2, validator3, validator4));
    final ContractConfirmedEquivocationProvider provider =
        new ContractConfirmedEquivocationProvider(
            controller, CONTRACT_ADDRESS, h -> h != null && h.getNumber() > 0, committeeProvider);

    // Cycle 11: Fabricated record 0 does NOT block genuine pairAB -> excluded with activationCycle 11
    final Collection<ConfirmedEquivocation> cycle11 =
        provider.getConfirmedEquivocations(parentBlock10, 11L);
    assertThat(cycle11).hasSize(1);
    assertThat(cycle11.iterator().next().activationCycle()).isEqualTo(11L);

    // Cycle 12: Still active from pairAB (cycles 11 and 12)
    final Collection<ConfirmedEquivocation> cycle12 =
        provider.getConfirmedEquivocations(parentBlock11, 12L);
    assertThat(cycle12).hasSize(1);
    assertThat(cycle12.iterator().next().activationCycle()).isEqualTo(11L);

    // Cycle 13: pairAB expired; second genuine pairAC for SAME offence MUST NOT extend exclusion
    assertThat(provider.getConfirmedEquivocations(parentBlock12, 13L)).isEmpty();
  }

  private static String encodeSingleUint256(final long value) {
    return FunctionEncoder.encodeConstructor(List.of(new Uint256(BigInteger.valueOf(value))));
  }

  private static void stubSimCall(
      final TransactionSimulator simulator,
      final BlockHeader parentHeader,
      final Function function,
      final Bytes outputBytes) {
    final Bytes callData = Bytes.fromHexString(FunctionEncoder.encode(function));
    final TransactionProcessingResult procResult =
        TransactionProcessingResult.successful(
            List.of(), 0L, 0L, outputBytes, Optional.empty(), ValidationResult.valid());
    final TransactionSimulatorResult simResult =
        new TransactionSimulatorResult(mock(Transaction.class), procResult);
    when(simulator.process(
            org.mockito.ArgumentMatchers.argThat(
                cp ->
                    cp != null
                        && Optional.of(CONTRACT_ADDRESS).equals(cp.getTo())
                        && Optional.of(callData).equals(cp.getPayload())),
            eq(Optional.empty()),
            any(),
            any(),
            eq(parentHeader)))
        .thenReturn(Optional.of(simResult));
  }

  private WeightedValidatorSelector createSelector(
      final ConsensusConfirmedEquivocationProvider provider) {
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

    return new WeightedValidatorSelector(
        config,
        scoreCalculator,
        vrfService,
        new InMemoryVrfAnnouncementStore(),
        new SelectedCommitteeStore(),
        provider,
        policy);
  }

  private static BlockHeader mockParentHeader(final long number) {
    final BlockHeader header = mock(BlockHeader.class);
    when(header.getNumber()).thenReturn(number);
    when(header.getHash()).thenReturn(Hash.hash(Bytes.ofUnsignedLong(number + 100)));
    return header;
  }
}
