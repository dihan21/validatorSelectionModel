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

import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceVerifier.VerifiedPrepareEquivocation;
import org.hyperledger.besu.ethereum.core.BlockHeader;

import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * Provides consensus-confirmed PREPARE equivocation records for deterministic validator selection.
 *
 * <p>Implementations must return only shared, consensus-confirmed evidence (for example, evidence
 * committed on-chain or in finalized block state) rather than node-local asynchronous gossip.
 */
@FunctionalInterface
public interface ConsensusConfirmedEquivocationProvider {

  /** Default no-op provider used until a shared consensus-confirmed evidence state is wired. */
  ConsensusConfirmedEquivocationProvider NONE = selectionCycle -> List.of();

  /**
   * Returns all consensus-confirmed equivocation records relevant to the given selection cycle.
   *
   * @param selectionCycle the upcoming selection cycle (block height)
   * @return consensus-confirmed equivocation records
   */
  Collection<ConfirmedEquivocation> getConfirmedEquivocations(long selectionCycle);

  /**
   * Returns all consensus-confirmed equivocation records evaluated against the exact finalized
   * parent block state for the given selection cycle.
   *
   * @param parentHeader finalized parent block header whose state root anchors the query
   * @param selectionCycle the upcoming selection cycle (block height)
   * @return consensus-confirmed equivocation records
   */
  default Collection<ConfirmedEquivocation> getConfirmedEquivocations(
      final BlockHeader parentHeader, final long selectionCycle) {
    return getConfirmedEquivocations(selectionCycle);
  }

  /**
   * A consensus-confirmed equivocation evidence record and the selection cycle at which its
   * exclusion penalty activates.
   *
   * @param evidence the verified PREPARE equivocation evidence
   * @param activationCycle the first selection cycle at which exclusion applies
   */
  record ConfirmedEquivocation(VerifiedPrepareEquivocation evidence, long activationCycle) {
    public ConfirmedEquivocation(
        final VerifiedPrepareEquivocation evidence, final long activationCycle) {
      this.evidence = Objects.requireNonNull(evidence, "evidence must not be null");
      if (activationCycle < 0) {
        throw new IllegalArgumentException("activationCycle must be non-negative");
      }
      this.activationCycle = activationCycle;
    }
  }
}
