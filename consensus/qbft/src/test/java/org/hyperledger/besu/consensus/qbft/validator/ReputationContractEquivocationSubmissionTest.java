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
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.hyperledger.besu.consensus.common.bft.BftBlockInterface;
import org.hyperledger.besu.consensus.common.bft.ConsensusRoundIdentifier;
import org.hyperledger.besu.consensus.common.validator.ValidatorProvider;
import org.hyperledger.besu.consensus.qbft.core.messagewrappers.Prepare;
import org.hyperledger.besu.consensus.qbft.core.payload.MessageFactory;
import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceStore;
import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceVerifier;
import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceVerifier.VerifiedPrepareEquivocation;
import org.hyperledger.besu.consensus.qbft.core.statemachine.OnlineValidatorTracker;
import org.hyperledger.besu.consensus.qbft.core.types.QbftBlockCodec;
import org.hyperledger.besu.crypto.KeyPair;
import org.hyperledger.besu.crypto.SignatureAlgorithmFactory;
import org.hyperledger.besu.cryptoservices.NodeKey;
import org.hyperledger.besu.cryptoservices.NodeKeyUtils;
import org.hyperledger.besu.datatypes.Address;
import org.hyperledger.besu.datatypes.Hash;
import org.hyperledger.besu.ethereum.api.query.BlockchainQueries;
import org.hyperledger.besu.ethereum.chain.Blockchain;
import org.hyperledger.besu.ethereum.core.BlockHeader;
import org.hyperledger.besu.ethereum.core.Transaction;
import org.hyperledger.besu.ethereum.core.Util;
import org.hyperledger.besu.ethereum.eth.transactions.TransactionPool;
import org.hyperledger.besu.ethereum.mainnet.ValidationResult;
import org.hyperledger.besu.ethereum.transaction.TransactionInvalidReason;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

public class ReputationContractEquivocationSubmissionTest {

  private static final Address CONTRACT_ADDRESS =
      Address.fromHexString("0xA7B7C52bd883D159d87078BD0562481747AbC638");

  private final ConsensusRoundIdentifier roundId = new ConsensusRoundIdentifier(12L, 1);
  private final Hash digestA = Hash.fromHexStringLenient("0x01");
  private final Hash digestB = Hash.fromHexStringLenient("0x02");

  private Address accusedValidator;
  private Address proposerAddress;
  private KeyPair proposerKeyPair;
  private MessageFactory accusedFactory;
  private EquivocationEvidenceVerifier verifier;
  private EquivocationEvidenceStore evidenceStore;

  @BeforeEach
  public void setUp() {
    final QbftBlockCodec blockEncoder = mock(QbftBlockCodec.class);
    final NodeKey accusedKey = NodeKeyUtils.generate();
    accusedValidator = Util.publicKeyToAddress(accusedKey.getPublicKey());
    accusedFactory = new MessageFactory(accusedKey, blockEncoder);

    proposerKeyPair = SignatureAlgorithmFactory.getInstance().generateKeyPair();
    proposerAddress = Util.publicKeyToAddress(proposerKeyPair.getPublicKey());

    verifier = new EquivocationEvidenceVerifier();
    evidenceStore = new EquivocationEvidenceStore();
  }

  @Test
  public void encodesExactAbiSelectorAndSubmitsValidRlpPreparedMessages() {
    final TransactionPool transactionPool = mock(TransactionPool.class);
    when(transactionPool.getNextNonceForSender(proposerAddress)).thenReturn(OptionalLong.of(7L));
    when(transactionPool.addTransactionViaApi(any())).thenReturn(ValidationResult.valid());

    final BlockchainQueries blockchainQueries = mock(BlockchainQueries.class);
    final ReputationContractTransactionSender sender =
        new ReputationContractTransactionSender(
            transactionPool, blockchainQueries, proposerKeyPair, proposerAddress);

    final Prepare prepareA = accusedFactory.createPrepare(roundId, digestA);
    final Prepare prepareB = accusedFactory.createPrepare(roundId, digestB);
    final Bytes32 evidenceId =
        ReputationContractUpdateService.computeEvidenceId(
            new VerifiedPrepareEquivocation(roundId, accusedValidator, prepareA, prepareB));

    final Bytes rlpA = prepareA.encode();
    final Bytes rlpB = prepareB.encode();

    final Bytes expectedSelector =
        Hash.hash(
                Bytes.wrap(
                    "recordEquivocationEvidence(address,bytes32,uint256,uint256,bytes,bytes)"
                        .getBytes(StandardCharsets.UTF_8)))
            .getBytes()
            .slice(0, 4);

    final Bytes payload =
        sender.buildRecordEquivocationEvidencePayload(
            accusedValidator, evidenceId, 12L, 1, rlpA, rlpB);
    assertThat(payload.slice(0, 4)).isEqualTo(expectedSelector);

    // Original signed PREPARE RLP round-trips without losing signature or payload fields
    assertThat(Prepare.decode(rlpA).getAuthor()).isEqualTo(accusedValidator);
    assertThat(Prepare.decode(rlpA).getDigest()).isEqualTo(digestA);
    assertThat(Prepare.decode(rlpB).getDigest()).isEqualTo(digestB);

    final boolean submitted =
        sender.submitEquivocationEvidenceTransaction(
            CONTRACT_ADDRESS, accusedValidator, evidenceId, 12L, 1, rlpA, rlpB);
    assertThat(submitted).isTrue();

    final ArgumentCaptor<Transaction> txCaptor = ArgumentCaptor.forClass(Transaction.class);
    verify(transactionPool).addTransactionViaApi(txCaptor.capture());
    assertThat(txCaptor.getValue().getTo()).contains(CONTRACT_ADDRESS);
    assertThat(txCaptor.getValue().getNonce()).isEqualTo(7L);
    assertThat(txCaptor.getValue().getPayload()).isEqualTo(payload);

    // Returns false when pool rejects the transaction
    when(transactionPool.addTransactionViaApi(any()))
        .thenReturn(ValidationResult.invalid(TransactionInvalidReason.NONCE_TOO_LOW));
    assertThat(
            sender.submitEquivocationEvidenceTransaction(
                CONTRACT_ADDRESS, accusedValidator, evidenceId, 12L, 1, rlpA, rlpB))
        .isFalse();
  }

  @Test
  public void computesDeterministicOrderIndependentEvidenceId() {
    final Prepare prepareA = accusedFactory.createPrepare(roundId, digestA);
    final Prepare prepareB = accusedFactory.createPrepare(roundId, digestB);

    final VerifiedPrepareEquivocation orderAB =
        verifier.verify(prepareA, prepareB).orElseThrow();
    final VerifiedPrepareEquivocation orderBA =
        verifier.verify(prepareB, prepareA).orElseThrow();

    final Bytes32 idAB = ReputationContractUpdateService.computeEvidenceId(orderAB);
    final Bytes32 idBA = ReputationContractUpdateService.computeEvidenceId(orderBA);

    assertThat(idAB).isEqualTo(idBA);
  }

  @Test
  public void skipsUnverifiedEvidencePreventsDuplicatesAndRetriesFailedSubmissions() {
    final Prepare prepareA = accusedFactory.createPrepare(roundId, digestA);
    final Prepare prepareB = accusedFactory.createPrepare(roundId, digestB);
    final VerifiedPrepareEquivocation valid =
        verifier.verify(prepareA, prepareB).orElseThrow();

    // Unverified (identical digests) evidence injected directly into store must never be submitted
    final VerifiedPrepareEquivocation invalid =
        new VerifiedPrepareEquivocation(roundId, accusedValidator, prepareA, prepareA);
    final EquivocationEvidenceStore invalidOnlyStore = new EquivocationEvidenceStore();
    invalidOnlyStore.store(invalid);

    final ReputationContractTransactionSender sender =
        mock(ReputationContractTransactionSender.class);
    final ReputationContractUpdateService invalidService =
        createUpdateService(sender, invalidOnlyStore);

    assertThat(invalidService.submitPendingEquivocationEvidence()).isZero();
    verify(sender, never())
        .submitEquivocationEvidenceTransaction(
            any(), any(), any(), anyLong(), anyInt(), any(), any());

    // Valid evidence: first submission fails -> remains retryable; second succeeds; third skipped
    evidenceStore.store(valid);
    when(sender.submitEquivocationEvidenceTransaction(
            any(), any(), any(), anyLong(), anyInt(), any(), any()))
        .thenReturn(false)
        .thenReturn(true);

    final ReputationContractUpdateService service = createUpdateService(sender, evidenceStore);

    assertThat(service.submitPendingEquivocationEvidence()).isZero();
    assertThat(evidenceStore.size()).isEqualTo(1);

    assertThat(service.submitPendingEquivocationEvidence()).isEqualTo(1);
    assertThat(service.submitPendingEquivocationEvidence()).isZero();

    verify(sender, times(2))
        .submitEquivocationEvidenceTransaction(
            eq(CONTRACT_ADDRESS),
            eq(accusedValidator),
            eq(ReputationContractUpdateService.computeEvidenceId(valid)),
            eq(12L),
            eq(1),
            any(),
            any());
  }

  @Test
  public void preservesFinalizedBlockUpdatesWhileSubmittingVerifiedEvidence() {
    final Prepare prepareA = accusedFactory.createPrepare(roundId, digestA);
    final Prepare prepareB = accusedFactory.createPrepare(roundId, digestB);
    final VerifiedPrepareEquivocation valid =
        verifier.verify(prepareA, prepareB).orElseThrow();
    evidenceStore.store(valid);

    final Blockchain blockchain = mock(Blockchain.class);
    final BlockHeader parentHeader = mock(BlockHeader.class);
    final BlockHeader finalizedHeader = mock(BlockHeader.class);
    when(finalizedHeader.getNumber()).thenReturn(15L);
    when(blockchain.getBlockHeader(14L)).thenReturn(Optional.of(parentHeader));

    final ValidatorProvider validatorProvider = mock(ValidatorProvider.class);
    when(validatorProvider.getValidatorsAfterBlock(parentHeader))
        .thenReturn(List.of(proposerAddress));

    final BftBlockInterface bftBlockInterface = mock(BftBlockInterface.class);
    when(bftBlockInterface.validatorsInBlock(finalizedHeader))
        .thenReturn(List.of(proposerAddress));
    when(bftBlockInterface.getCommitters(finalizedHeader)).thenReturn(List.of(proposerAddress));

    final OnlineValidatorTracker onlineTracker = new OnlineValidatorTracker();
    onlineTracker.recordOnline(15L, proposerAddress);
    final SelectedCommitteeStore committeeStore = new SelectedCommitteeStore();
    committeeStore.put(15L, List.of(proposerAddress));

    final ReputationContractTransactionSender sender =
        mock(ReputationContractTransactionSender.class);
    when(sender.submitEquivocationEvidenceTransaction(
            any(), any(), any(), anyLong(), anyInt(), any(), any()))
        .thenReturn(true);

    final ReputationContractUpdateService service =
        new ReputationContractUpdateService(
            blockchain,
            validatorProvider,
            proposerAddress,
            CONTRACT_ADDRESS,
            sender,
            bftBlockInterface,
            onlineTracker,
            committeeStore,
            evidenceStore);

    service.onFinalizedBlock(finalizedHeader);

    verify(sender)
        .prepareRecordFinalizedBlockTransaction(
            eq(CONTRACT_ADDRESS),
            eq(15L),
            any(),
            eq(List.of(proposerAddress)),
            eq(List.of(proposerAddress)),
            eq(List.of()));
    assertThat(committeeStore.get(15L)).isEmpty();
    assertThat(onlineTracker.getOnlineValidators(15L)).isEmpty();

    verify(sender)
        .submitEquivocationEvidenceTransaction(
            eq(CONTRACT_ADDRESS),
            eq(accusedValidator),
            eq(ReputationContractUpdateService.computeEvidenceId(valid)),
            eq(12L),
            eq(1),
            any(),
            any());
  }

  private ReputationContractUpdateService createUpdateService(
      final ReputationContractTransactionSender sender, final EquivocationEvidenceStore store) {
    return new ReputationContractUpdateService(
        mock(Blockchain.class),
        mock(ValidatorProvider.class),
        proposerAddress,
        CONTRACT_ADDRESS,
        sender,
        mock(BftBlockInterface.class),
        new OnlineValidatorTracker(),
        new SelectedCommitteeStore(),
        store);
  }
}
