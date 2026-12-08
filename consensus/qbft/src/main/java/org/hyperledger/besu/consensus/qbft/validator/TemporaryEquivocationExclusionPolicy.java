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

import org.hyperledger.besu.consensus.qbft.core.messagewrappers.Prepare;
import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceVerifier;
import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceVerifier.VerifiedPrepareEquivocation;
import org.hyperledger.besu.consensus.qbft.validator.ConsensusConfirmedEquivocationProvider.ConfirmedEquivocation;
import org.hyperledger.besu.datatypes.Address;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Deterministic temporary exclusion policy for validators with cryptographically verified PREPARE
 * equivocation evidence.
 *
 * <p>Proven equivocators are excluded for {@link #DEFAULT_EXCLUSION_CYCLES} consecutive selection
 * cycles starting at the evidence's activation cycle, after which eligibility is automatically
 * restored. Unverified accusations are never excluded, and exclusion is skipped if removing the
 * penalized validators would violate minimum validator liveness/quorum requirements.
 */
public class TemporaryEquivocationExclusionPolicy {

  private static final Logger LOG =
      LoggerFactory.getLogger(TemporaryEquivocationExclusionPolicy.class);

  public static final int DEFAULT_EXCLUSION_CYCLES = 2;
  public static final int DEFAULT_MINIMUM_VALIDATORS = 3;

  private final EquivocationEvidenceVerifier verifier;
  private final int exclusionCycles;
  private final int minimumValidators;

  /** Instantiates the default 2-cycle exclusion policy with a 3-validator minimum floor. */
  public TemporaryEquivocationExclusionPolicy() {
    this(
        new EquivocationEvidenceVerifier(),
        DEFAULT_EXCLUSION_CYCLES,
        DEFAULT_MINIMUM_VALIDATORS);
  }

  /**
   * Instantiates a {@link TemporaryEquivocationExclusionPolicy}.
   *
   * @param verifier cryptographic verifier used to validate equivocation evidence
   * @param exclusionCycles number of selection cycles a proven equivocator is excluded
   * @param minimumValidators minimum number of eligible validators required to preserve liveness
   */
  public TemporaryEquivocationExclusionPolicy(
      final EquivocationEvidenceVerifier verifier,
      final int exclusionCycles,
      final int minimumValidators) {
    this.verifier = Objects.requireNonNull(verifier, "verifier must not be null");
    if (exclusionCycles < 1) {
      throw new IllegalArgumentException("exclusionCycles must be at least 1");
    }
    if (minimumValidators < 1) {
      throw new IllegalArgumentException("minimumValidators must be at least 1");
    }
    this.exclusionCycles = exclusionCycles;
    this.minimumValidators = minimumValidators;
  }

  /**
   * Verifies two signed {@link Prepare} messages and wraps valid evidence into a {@link
   * ConfirmedEquivocation} record for the given activation cycle.
   *
   * @param first the first signed Prepare message
   * @param second the second signed Prepare message
   * @param activationCycle the first selection cycle at which exclusion applies
   * @return confirmed record if cryptographically valid, otherwise empty
   */
  public Optional<ConfirmedEquivocation> verifyAndConfirm(
      final Prepare first, final Prepare second, final long activationCycle) {
    if (activationCycle < 0) {
      return Optional.empty();
    }
    return verifier
        .verify(first, second)
        .map(verified -> new ConfirmedEquivocation(verified, activationCycle));
  }

  /**
   * Filters candidate validators before weighted selection, excluding validators whose verified
   * equivocation penalty is active at {@code selectionCycle}, while preserving minimum validator
   * requirements.
   *
   * @param candidates ordered candidate validators
   * @param confirmedEquivocations consensus-confirmed equivocation records
   * @param selectionCycle the upcoming selection cycle (block height)
   * @return eligible candidates for weighted validator selection
   */
  public List<Address> filterEligibleCandidates(
      final List<Address> candidates,
      final Collection<ConfirmedEquivocation> confirmedEquivocations,
      final long selectionCycle) {
    if (candidates == null || candidates.isEmpty()) {
      return List.of();
    }
    if (confirmedEquivocations == null || confirmedEquivocations.isEmpty()) {
      return List.copyOf(candidates);
    }

    final Set<Address> excludedValidators = new LinkedHashSet<>();
    for (final ConfirmedEquivocation record : confirmedEquivocations) {
      if (record == null || record.evidence() == null) {
        continue;
      }
      if (!isWithinExclusionWindow(record.activationCycle(), selectionCycle)) {
        continue;
      }
      final VerifiedPrepareEquivocation evidence = record.evidence();
      final Optional<VerifiedPrepareEquivocation> reVerified =
          verifier.verify(evidence.firstPrepare(), evidence.secondPrepare());
      if (reVerified.isEmpty() || !reVerified.get().author().equals(evidence.author())) {
        LOG.debug(
            "Ignoring unverified equivocation record for claimed author={} at cycle={}",
            evidence.author(),
            selectionCycle);
        continue;
      }
      excludedValidators.add(reVerified.get().author());
    }

    if (excludedValidators.isEmpty()) {
      return List.copyOf(candidates);
    }

    final List<Address> eligible =
        candidates.stream().filter(address -> !excludedValidators.contains(address)).toList();

    final int requiredMinimum = Math.min(minimumValidators, candidates.size());
    if (eligible.size() < requiredMinimum) {
      LOG.warn(
          "Skipping equivocation exclusion at cycle={} because remaining eligible validators ({}) "
              + "would fall below minimum required ({})",
          selectionCycle,
          eligible.size(),
          requiredMinimum);
      return List.copyOf(candidates);
    }

    LOG.info(
        "Temporarily excluded {} proven equivocator(s) at cycle={}: {}",
        candidates.size() - eligible.size(),
        selectionCycle,
        excludedValidators);
    return eligible;
  }

  public int getExclusionCycles() {
    return exclusionCycles;
  }

  public int getMinimumValidators() {
    return minimumValidators;
  }

  private boolean isWithinExclusionWindow(
      final long activationCycle, final long selectionCycle) {
    return selectionCycle >= activationCycle
        && selectionCycle < activationCycle + exclusionCycles;
  }
}
