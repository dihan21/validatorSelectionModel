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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.hyperledger.besu.consensus.common.bft.ConsensusRoundIdentifier;
import org.hyperledger.besu.consensus.qbft.core.messagewrappers.Prepare;
import org.hyperledger.besu.consensus.qbft.core.payload.MessageFactory;
import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceVerifier;
import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceVerifier.VerifiedPrepareEquivocation;
import org.hyperledger.besu.consensus.qbft.core.types.QbftBlockCodec;
import org.hyperledger.besu.consensus.qbft.validator.ConsensusConfirmedEquivocationProvider.ConfirmedEquivocation;
import org.hyperledger.besu.consensus.qbft.validator.ValidatorContractController.OnChainEquivocationEvidence;
import org.hyperledger.besu.consensus.qbft.validator.ValidatorContractController.OnChainExclusionWindow;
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

    // Before activation cycle (cycle 10, activationCycle 11): contract says not excluded
    when(controller.getExclusionWindow(parentBlock10, CONTRACT_ADDRESS, validator1, 10L))
        .thenReturn(new OnChainExclusionWindow(false, BigInteger.ZERO, BigInteger.ZERO));
    // Active cycles 11 and 12
    when(controller.getExclusionWindow(parentBlock10, CONTRACT_ADDRESS, validator1, 11L))
        .thenReturn(
            new OnChainExclusionWindow(true, BigInteger.valueOf(11L), BigInteger.valueOf(13L)));
    when(controller.getExclusionWindow(parentBlock11, CONTRACT_ADDRESS, validator1, 12L))
        .thenReturn(
            new OnChainExclusionWindow(true, BigInteger.valueOf(11L), BigInteger.valueOf(13L)));
    // Expired at cycle 13
    when(controller.getExclusionWindow(parentBlock12, CONTRACT_ADDRESS, validator1, 13L))
        .thenReturn(new OnChainExclusionWindow(false, BigInteger.ZERO, BigInteger.ZERO));

    final ContractConfirmedEquivocationProvider provider =
        new ContractConfirmedEquivocationProvider(controller, CONTRACT_ADDRESS);

    // Before activation cycle
    assertThat(provider.getConfirmedEquivocations(parentBlock10, 10L)).isEmpty();
    // Cycles 11 and 12 active
    assertThat(provider.getConfirmedEquivocations(parentBlock10, 11L)).hasSize(1);
    assertThat(provider.getConfirmedEquivocations(parentBlock11, 12L)).hasSize(1);
    // Cycle 13 expired
    assertThat(provider.getConfirmedEquivocations(parentBlock12, 13L)).isEmpty();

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

    final ContractConfirmedEquivocationProvider provider =
        new ContractConfirmedEquivocationProvider(controller, CONTRACT_ADDRESS);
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
    when(controller.getExclusionWindow(parentHeader, CONTRACT_ADDRESS, validator1, 11L))
        .thenReturn(
            new OnChainExclusionWindow(true, BigInteger.valueOf(11L), BigInteger.valueOf(13L)));

    final ContractConfirmedEquivocationProvider provider =
        new ContractConfirmedEquivocationProvider(controller, CONTRACT_ADDRESS);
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

    final ContractConfirmedEquivocationProvider provider =
        new ContractConfirmedEquivocationProvider(
            controller, CONTRACT_ADDRESS, header -> header.getNumber() >= 2L);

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
    when(controller.getExclusionWindow(postDeployBlock10, CONTRACT_ADDRESS, validator1, 11L))
        .thenReturn(
            new OnChainExclusionWindow(true, BigInteger.valueOf(11L), BigInteger.valueOf(13L)));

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

    final Function getWinFn =
        new Function(
            ValidatorContractController.GET_EXCLUSION_WINDOW,
            List.of(
                new org.web3j.abi.datatypes.Address(validator1.toHexString()),
                new Uint256(BigInteger.valueOf(11L))),
            List.of());
    final Bytes encodedWindow =
        Bytes.fromHexString(
            "0x"
                + FunctionEncoder.encodeConstructor(
                    List.of(
                        new Bool(true),
                        new Uint256(BigInteger.valueOf(11L)),
                        new Uint256(BigInteger.valueOf(13L)))));
    stubSimCall(simulator, parentHeader, getWinFn, encodedWindow);

    final ContractConfirmedEquivocationProvider provider =
        new ContractConfirmedEquivocationProvider(controller, CONTRACT_ADDRESS);
    final Collection<ConfirmedEquivocation> confirmed =
        provider.getConfirmedEquivocations(parentHeader, 11L);
    assertThat(confirmed).hasSize(1);
    final ConfirmedEquivocation record = confirmed.iterator().next();
    assertThat(record.evidence().author()).isEqualTo(validator1);
    assertThat(record.activationCycle()).isEqualTo(11L);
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
