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

import org.hyperledger.besu.consensus.qbft.core.messagewrappers.PrepareEquivocationEvidenceMessage;
import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceVerifier.VerifiedPrepareEquivocation;
import org.hyperledger.besu.consensus.qbft.core.statemachine.PrepareEquivocationDetector.PrepareConflict;
import org.hyperledger.besu.consensus.qbft.core.types.PrepareEquivocationEvidenceHandler;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Handles both locally detected {@link PrepareConflict} observations and peer-to-peer {@link
 * PrepareEquivocationEvidenceMessage}s by independently verifying both signed PREPARE messages via
 * {@link EquivocationEvidenceVerifier}, persisting only newly verified evidence in {@link
 * EquivocationEvidenceStore}, and optionally broadcasting newly detected local evidence.
 */
public class EquivocationEvidenceHandler
    implements Consumer<PrepareConflict>, PrepareEquivocationEvidenceHandler {

  private static final Logger LOG = LoggerFactory.getLogger(EquivocationEvidenceHandler.class);

  private final EquivocationEvidenceVerifier verifier;
  private final EquivocationEvidenceStore store;
  private final Consumer<VerifiedPrepareEquivocation> evidenceBroadcaster;

  /**
   * Instantiates a new {@link EquivocationEvidenceHandler} without P2P broadcasting.
   *
   * @param verifier the cryptographic equivocation verifier
   * @param store the node-scoped evidence store
   */
  public EquivocationEvidenceHandler(
      final EquivocationEvidenceVerifier verifier, final EquivocationEvidenceStore store) {
    this(verifier, store, evidence -> {});
  }

  /**
   * Instantiates a new {@link EquivocationEvidenceHandler} with a P2P broadcaster for newly
   * verified local equivocation evidence.
   *
   * @param verifier the cryptographic equivocation verifier
   * @param store the node-scoped evidence store
   * @param evidenceBroadcaster callback invoked once when new local verified evidence is stored
   */
  public EquivocationEvidenceHandler(
      final EquivocationEvidenceVerifier verifier,
      final EquivocationEvidenceStore store,
      final Consumer<VerifiedPrepareEquivocation> evidenceBroadcaster) {
    this.verifier = Objects.requireNonNull(verifier, "verifier must not be null");
    this.store = Objects.requireNonNull(store, "store must not be null");
    this.evidenceBroadcaster =
        Objects.requireNonNull(evidenceBroadcaster, "evidenceBroadcaster must not be null");
  }

  @Override
  public void accept(final PrepareConflict conflict) {
    if (conflict == null) {
      return;
    }
    final Optional<VerifiedPrepareEquivocation> verified = verifier.verify(conflict);
    if (verified.isEmpty()) {
      LOG.debug(
          "Discarded unverified PrepareConflict for round={} author={}",
          conflict.roundIdentifier(),
          conflict.author());
      return;
    }
    final VerifiedPrepareEquivocation evidence = verified.get();
    if (store.store(evidence)) {
      LOG.warn(
          "Stored verified PREPARE equivocation evidence for round={} author={} firstDigest={} secondDigest={}",
          evidence.roundIdentifier(),
          evidence.author(),
          evidence.firstPrepare().getDigest(),
          evidence.secondPrepare().getDigest());
      evidenceBroadcaster.accept(evidence);
    }
  }

  @Override
  public boolean handle(final PrepareEquivocationEvidenceMessage message) {
    if (message == null) {
      return false;
    }
    final Optional<VerifiedPrepareEquivocation> verified =
        verifier.verify(message.getFirstPrepare(), message.getSecondPrepare());
    if (verified.isEmpty()) {
      LOG.debug(
          "Discarded invalid PREPARE equivocation evidence from relayer={}", message.getAuthor());
      return false;
    }
    final VerifiedPrepareEquivocation evidence = verified.get();
    if (!message.getRoundIdentifier().equals(evidence.roundIdentifier())) {
      LOG.debug(
          "Discarded PREPARE equivocation evidence with mismatched round={} embeddedRound={}",
          message.getRoundIdentifier(),
          evidence.roundIdentifier());
      return false;
    }
    final boolean stored = store.store(evidence);
    if (stored) {
      LOG.warn(
          "Stored peer-reported PREPARE equivocation evidence for round={} author={} relayer={}",
          evidence.roundIdentifier(),
          evidence.author(),
          message.getAuthor());
    }
    return stored;
  }
}
