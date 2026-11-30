package com.milano.quotation.logistics;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Run the full publication/import/rollback contract against the web adapter too. */
class WebLogisticsPublicationServiceTest extends LogisticsServiceTest {
    @Override
    LogisticsService createService(LogisticsProviderRepository providers, LogisticsChannelRepository channels,
            LogisticsVersionRepository versions, LogisticsWorkbookService workbooks, LogisticsDatasetGuard guard) {
        return new WebLogisticsPublicationService(providers, channels, versions, workbooks, guard);
    }

    @Test void publicationDoesNotMaterializeHistoryAndRestoresReadsAfterFailure() {
        var original = mock(LogisticsVersionRepository.class);
        var scope = new WebLogisticsPublicationService.PublicationScope(original);
        var id = UUID.randomUUID();
        var current = new LogisticsVersionEntity();
        var historical = new LogisticsVersionEntity();
        when(original.findByChannelIdAndStatus(id, "published")).thenReturn(List.of(current));
        when(original.findByChannelIdOrderByVersionNumberDesc(id)).thenReturn(List.of(current, historical));
        assertEquals(List.of(current), scope.run(() -> scope.repository.findByChannelIdOrderByVersionNumberDesc(id)));
        verify(original, never()).findByChannelIdOrderByVersionNumberDesc(id);
        assertThrows(IllegalStateException.class, () -> scope.run(() -> { throw new IllegalStateException("failed"); }));
        assertEquals(List.of(current, historical), scope.repository.findByChannelIdOrderByVersionNumberDesc(id));
    }

    @Test void concurrentHistoryReadsRetainTheirFullResults() throws Exception {
        var original = mock(LogisticsVersionRepository.class);
        var scope = new WebLogisticsPublicationService.PublicationScope(original);
        var id = UUID.randomUUID();
        var historical = new LogisticsVersionEntity();
        when(original.findByChannelIdOrderByVersionNumberDesc(id)).thenReturn(List.of(historical));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var publication = executor.submit(() -> scope.run(() -> {
                entered.countDown();
                try { assertTrue(release.await(10, TimeUnit.SECONDS)); }
                catch (InterruptedException failure) { throw new IllegalStateException(failure); }
                return scope.repository.findByChannelIdOrderByVersionNumberDesc(id);
            }));
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                assertEquals(List.of(historical), scope.repository.findByChannelIdOrderByVersionNumberDesc(id));
            } finally { release.countDown(); }
            assertEquals(List.of(), publication.get(10, TimeUnit.SECONDS));
        }
        verify(original).findByChannelIdAndStatus(id, "published");
        verify(original).findByChannelIdOrderByVersionNumberDesc(id);
    }

    @Test void onlyWebRuntimeSelectsBoundedServiceAndKeepsPriceHistoryNotification() {
        var history = mock(LogisticsPriceHistoryWorker.class);
        var context = new ApplicationContextRunner()
                .withUserConfiguration(LogisticsService.class, WebLogisticsPublicationService.class)
                .withBean(LogisticsProviderRepository.class, () -> mock(LogisticsProviderRepository.class))
                .withBean(LogisticsChannelRepository.class, () -> mock(LogisticsChannelRepository.class))
                .withBean(LogisticsVersionRepository.class, () -> mock(LogisticsVersionRepository.class))
                .withBean(LogisticsWorkbookService.class, () -> mock(LogisticsWorkbookService.class))
                .withBean(LogisticsDatasetGuard.class, () -> mock(LogisticsDatasetGuard.class))
                .withBean(LogisticsPriceHistoryWorker.class, () -> history);
        context.withPropertyValues("app.release.web-only=true").run(c -> {
            assertInstanceOf(WebLogisticsPublicationService.class, c.getBean(LogisticsService.class));
            assertSame(history, org.springframework.test.util.ReflectionTestUtils.getField(
                    c.getBean(LogisticsService.class), "priceHistory"));
        });
        context.withPropertyValues("app.release.web-only=false").run(c -> {
            assertEquals(LogisticsService.class, c.getBean(LogisticsService.class).getClass());
            assertTrue(c.getBeansOfType(WebLogisticsPublicationService.class).isEmpty());
        });
    }
}
