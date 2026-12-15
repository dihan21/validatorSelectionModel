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
package org.hyperledger.besu.consensus.qbft.core.types;

import org.hyperledger.besu.consensus.qbft.core.messagewrappers.PrepareEquivocationEvidenceMessage;

/** Handles incoming peer-to-peer PREPARE equivocation evidence messages. */
@FunctionalInterface
public interface PrepareEquivocationEvidenceHandler {

  /**
   * Verifies and processes an incoming PREPARE equivocation evidence message.
   *
   * @param message the received evidence message
   * @return {@code true} if the evidence was valid and newly stored (and may be gossiped), {@code
   *     false} if invalid or duplicate
   */
  boolean handle(PrepareEquivocationEvidenceMessage message);
}
