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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.hyperledger.besu.consensus.common.bft.ConsensusRoundIdentifier;
import org.hyperledger.besu.consensus.qbft.core.messagewrappers.Prepare;
import org.hyperledger.besu.consensus.qbft.core.payload.MessageFactory;
import org.hyperledger.besu.consensus.qbft.core.statemachine.EquivocationEvidenceVerifier.VerifiedPrepareEquivocation;
import org.hyperledger.besu.consensus.qbft.core.types.QbftBlockCodec;
import org.hyperledger.besu.cryptoservices.NodeKeyUtils;
import org.hyperledger.besu.datatypes.Hash;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
public class EquivocationEvidenceStoreTest {

  private final Hash digestA = Hash.fromHexStringLenient("0x01");
  private final Hash digestB = Hash.fromHexStringLenient("0x02");

  @Mock private QbftBlockCodec blockEncoder;

  private MessageFactory factory1;
  private MessageFactory factory2;
  private EquivocationEvidenceVerifier verifier;

  @BeforeEach
  public void setup() {
    factory1 = new MessageFactory(NodeKeyUtils.generate(), blockEncoder);
    factory2 = new MessageFactory(NodeKeyUtils.generate(), blockEncoder);
    verifier = new EquivocationEvidenceVerifier();
  }

  private VerifiedPrepareEquivocation createEvidence(
      final MessageFactory factory, final long height, final int round) {
    final ConsensusRoundIdentifier roundId = new ConsensusRoundIdentifier(height, round);
    final Prepare first = factory.createPrepare(roundId, digestA);
    final Prepare second = factory.createPrepare(roundId, digestB);
    return verifier.verify(first, second).orElseThrow();
  }

  @Test
  public void storesAndDeduplicatesPerRoundAndAuthor() {
    final EquivocationEvidenceStore store = new EquivocationEvidenceStore();
    final VerifiedPrepareEquivocation evidence = createEvidence(factory1, 10L, 0);
    final VerifiedPrepareEquivocation duplicate = createEvidence(factory1, 10L, 0);

    assertThat(store.store(evidence)).isTrue();
    assertThat(store.store(duplicate)).isFalse();
    assertThat(store.size()).isEqualTo(1);
    assertThat(store.get(new ConsensusRoundIdentifier(10L, 0), evidence.author()))
        .contains(evidence);
  }

  @Test
  public void preservesEvidenceAcrossRoundsAndHeightsAndSupportsQueries() {
    final EquivocationEvidenceStore store = new EquivocationEvidenceStore();
    final VerifiedPrepareEquivocation h1r0 = createEvidence(factory1, 1L, 0);
    final VerifiedPrepareEquivocation h1r1 = createEvidence(factory1, 1L, 1);
    final VerifiedPrepareEquivocation h2r0 = createEvidence(factory2, 2L, 0);

    assertThat(store.store(h1r0)).isTrue();
    assertThat(store.store(h1r1)).isTrue();
    assertThat(store.store(h2r0)).isTrue();

    assertThat(store.getAll()).containsExactly(h1r0, h1r1, h2r0);
    assertThat(store.getForHeight(1L)).containsExactly(h1r0, h1r1);
    assertThat(store.getForHeight(2L)).containsExactly(h2r0);
    assertThat(store.getForAuthor(h1r0.author())).containsExactly(h1r0, h1r1);
  }

  @Test
  public void evictsOldestEntryWhenMaxEntriesExceeded() {
    final EquivocationEvidenceStore store = new EquivocationEvidenceStore(2);
    final VerifiedPrepareEquivocation e1 = createEvidence(factory1, 1L, 0);
    final VerifiedPrepareEquivocation e2 = createEvidence(factory1, 2L, 0);
    final VerifiedPrepareEquivocation e3 = createEvidence(factory1, 3L, 0);

    store.store(e1);
    store.store(e2);
    store.store(e3);

    assertThat(store.size()).isEqualTo(2);
    assertThat(store.get(e1.roundIdentifier(), e1.author())).isEmpty();
    assertThat(store.get(e2.roundIdentifier(), e2.author())).contains(e2);
    assertThat(store.get(e3.roundIdentifier(), e3.author())).contains(e3);
  }

  @Test
  public void supportsConcurrentWritesAndReadsSafely() throws Exception {
    final EquivocationEvidenceStore store = new EquivocationEvidenceStore(100);
    final int threads = 8;
    final ExecutorService executor = Executors.newFixedThreadPool(threads);
    final CountDownLatch startGate = new CountDownLatch(1);
    final List<Future<Boolean>> futures = new ArrayList<>();

    for (int i = 0; i < threads; i++) {
      final long height = i + 1L;
      futures.add(
          executor.submit(
              () -> {
                startGate.await();
                final VerifiedPrepareEquivocation evidence = createEvidence(factory1, height, 0);
                final boolean stored = store.store(evidence);
                store.getAll();
                return stored;
              }));
    }

    startGate.countDown();
    for (final Future<Boolean> future : futures) {
      assertThat(future.get()).isTrue();
    }
    executor.shutdownNow();
    assertThat(store.size()).isEqualTo(threads);
  }

  @Test
  public void rejectsNonPositiveMaxEntries() {
    assertThatThrownBy(() -> new EquivocationEvidenceStore(0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new EquivocationEvidenceStore(-5))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
