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

import org.hyperledger.besu.consensus.common.bft.ConsensusRoundIdentifier;
import org.hyperledger.besu.consensus.qbft.core.messagewrappers.Prepare;
import org.hyperledger.besu.consensus.qbft.core.payload.PreparePayload;
import org.hyperledger.besu.consensus.qbft.core.statemachine.PrepareEquivocationDetector.PrepareConflict;
import org.hyperledger.besu.crypto.SECPSignature;
import org.hyperledger.besu.crypto.SignatureAlgorithmFactory;
import org.hyperledger.besu.datatypes.Address;
import org.hyperledger.besu.datatypes.Hash;
import org.hyperledger.besu.ethereum.core.Util;
import org.hyperledger.besu.ethereum.rlp.RLP;
import org.hyperledger.besu.ethereum.rlp.RLPException;
import org.hyperledger.besu.ethereum.rlp.RLPInput;

import java.math.BigInteger;
import java.util.Collection;
import java.util.Optional;

/**
 * Independently verifies cryptographic evidence of PREPARE equivocation by re-decoding each
 * signed {@link Prepare} message, validating its ECDSA signature and low-S canonical form,
 * recovering the signer address from the payload signature hash, and checking that both messages
 * originate from the same validator for the same height and round with different block digests.
 */
public class EquivocationEvidenceVerifier {

  private static final BigInteger HALF_CURVE_ORDER =
      SignatureAlgorithmFactory.getInstance().getHalfCurveOrder();

  /** Instantiates a new {@link EquivocationEvidenceVerifier}. */
  public EquivocationEvidenceVerifier() {}

  /**
   * Verified cryptographic evidence of a PREPARE equivocation.
   *
   * @param roundIdentifier the height and round targeted by both messages
   * @param author the cryptographically recovered validator address
   * @param firstPrepare the first verified signed Prepare message
   * @param secondPrepare the second verified signed Prepare message with a different digest
   */
  public record VerifiedPrepareEquivocation(
      ConsensusRoundIdentifier roundIdentifier,
      Address author,
      Prepare firstPrepare,
      Prepare secondPrepare) {}

  /**
   * Verifies a {@link PrepareConflict} observation.
   *
   * @param conflict the conflict observation to verify
   * @return verified equivocation evidence if both signed messages are valid and conflicting
   */
  public Optional<VerifiedPrepareEquivocation> verify(final PrepareConflict conflict) {
    if (conflict == null) {
      return Optional.empty();
    }
    return verify(conflict.firstPrepare(), conflict.conflictingPrepare());
  }

  /**
   * Independently verifies two signed {@link Prepare} messages as equivocation evidence.
   *
   * @param first the first signed Prepare message
   * @param second the second signed Prepare message
   * @return verified equivocation evidence if both signatures are valid, recover to the same
   *     author, target the same height and round, and carry different block digests
   */
  public Optional<VerifiedPrepareEquivocation> verify(final Prepare first, final Prepare second) {
    if (first == null || second == null) {
      return Optional.empty();
    }

    final Optional<Address> recoveredFirst = recoverVerifiedSigner(first);
    final Optional<Address> recoveredSecond = recoverVerifiedSigner(second);
    if (recoveredFirst.isEmpty() || recoveredSecond.isEmpty()) {
      return Optional.empty();
    }

    final Address author = recoveredFirst.get();
    if (!author.equals(recoveredSecond.get())) {
      return Optional.empty();
    }

    if (!first.getRoundIdentifier().equals(second.getRoundIdentifier())) {
      return Optional.empty();
    }

    if (first.getDigest().equals(second.getDigest())) {
      return Optional.empty();
    }

    return Optional.of(
        new VerifiedPrepareEquivocation(first.getRoundIdentifier(), author, first, second));
  }

  /**
   * Independently verifies two signed {@link Prepare} messages and confirms the recovered signer
   * belongs to the supplied validator set.
   *
   * @param first the first signed Prepare message
   * @param second the second signed Prepare message
   * @param validators the authorized validator addresses
   * @return verified equivocation evidence if valid and authored by a validator in {@code
   *     validators}
   */
  public Optional<VerifiedPrepareEquivocation> verify(
      final Prepare first, final Prepare second, final Collection<Address> validators) {
    if (validators == null) {
      return Optional.empty();
    }
    return verify(first, second).filter(evidence -> validators.contains(evidence.author()));
  }

  private Optional<Address> recoverVerifiedSigner(final Prepare prepare) {
    try {
      final RLPInput rlpInput = RLP.input(prepare.encode());
      rlpInput.enterList();
      final PreparePayload decodedPayload = PreparePayload.readFrom(rlpInput);
      final SECPSignature signature =
          rlpInput.readBytes(SignatureAlgorithmFactory.getInstance()::decodeSignature);
      rlpInput.leaveList();

      if (signature.getS().compareTo(HALF_CURVE_ORDER) > 0) {
        return Optional.empty();
      }

      final Hash msgHash = decodedPayload.hashForSignature();
      final Address recoveredAuthor = Util.signatureToAddress(signature, msgHash);
      if (!recoveredAuthor.equals(prepare.getAuthor())) {
        return Optional.empty();
      }
      if (!decodedPayload.equals(prepare.getSignedPayload().getPayload())) {
        return Optional.empty();
      }
      return Optional.of(recoveredAuthor);
    } catch (final IllegalArgumentException | RLPException e) {
      return Optional.empty();
    }
  }
}
