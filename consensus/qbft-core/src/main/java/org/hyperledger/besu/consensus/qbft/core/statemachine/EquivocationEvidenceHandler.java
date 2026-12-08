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

import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceVerifier.VerifiedPrepareEquivocation;
import org.hyperledger.besu.consensus.qbft.core.statemachine.PrepareEquivocationDetector.PrepareConflict;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Handles {@link PrepareConflict} observations emitted by {@link RoundState} by independently
 * verifying both signed messages via {@link EquivocationEvidenceVerifier} and persisting valid
 * {@link VerifiedPrepareEquivocation} records into a node-scoped {@link EquivocationEvidenceStore}.
 */
public class EquivocationEvidenceHandler implements Consumer<PrepareConflict> {

  private static final Logger LOG = LoggerFactory.getLogger(EquivocationEvidenceHandler.class);

  private final EquivocationEvidenceVerifier verifier;
  private final EquivocationEvidenceStore store;

  /**
   * Instantiates a new {@link EquivocationEvidenceHandler}.
   *
   * @param verifier the cryptographic equivocation verifier
   * @param store the node-scoped evidence store
   */
  public EquivocationEvidenceHandler(
      final EquivocationEvidenceVerifier verifier, final EquivocationEvidenceStore store) {
    this.verifier = Objects.requireNonNull(verifier, "verifier must not be null");
    this.store = Objects.requireNonNull(store, "store must not be null");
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
    }
  }
}
