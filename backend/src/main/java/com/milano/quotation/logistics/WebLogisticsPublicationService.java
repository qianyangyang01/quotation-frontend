package com.milano.quotation.logistics;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Bounds publication reads in the independently deployed web runtime. Import and
 * history operations retain the original repository semantics. The shared worker
 * implementation stays byte-compatible, so this fix needs no worker restart.
 */
@Service
@Primary
@ConditionalOnProperty(name = "app.release.web-only", havingValue = "true")
public class WebLogisticsPublicationService extends LogisticsService {
    private final PublicationScope publication;

    @org.springframework.beans.factory.annotation.Autowired
    public WebLogisticsPublicationService(LogisticsProviderRepository providers,
            LogisticsChannelRepository channels, LogisticsVersionRepository versions,
            LogisticsWorkbookService workbooks, LogisticsDatasetGuard guard) {
        this(providers, channels, workbooks, guard, new PublicationScope(versions));
    }

    private WebLogisticsPublicationService(LogisticsProviderRepository providers,
            LogisticsChannelRepository channels, LogisticsWorkbookService workbooks,
            LogisticsDatasetGuard guard, PublicationScope publication) {
        super(providers, channels, publication.repository, workbooks, guard);
        this.publication = publication;
    }

    @Override
    @Transactional
    public JsonNode publishReviewed(UUID channelId, UUID versionId, String note, String actor,
            boolean removalConfirmed, boolean reviewConfirmed, boolean effectiveDateConfirmed) {
        return publication.run(() -> super.publishReviewed(channelId, versionId, note, actor,
                removalConfirmed, reviewConfirmed, effectiveDateConfirmed));
    }

    @Override
    @Transactional
    public ObjectNode publishProviderBatch(UUID providerId, ArrayNode selections, String note, String actor) {
        return publication.run(() -> super.publishProviderBatch(providerId, selections, note, actor));
    }

    // rollback first reads history and creates a draft through the unchanged parent;
    // its call to publishReviewed then enters the bounded publication scope above.
    static final class PublicationScope {
        private final ThreadLocal<Boolean> active = new ThreadLocal<>();
        final LogisticsVersionRepository repository;

        PublicationScope(LogisticsVersionRepository original) {
            repository = (LogisticsVersionRepository) Proxy.newProxyInstance(
                    LogisticsVersionRepository.class.getClassLoader(),
                    new Class<?>[]{LogisticsVersionRepository.class}, (proxy, method, args) -> {
                        if (Boolean.TRUE.equals(active.get())
                                && method.getName().equals("findByChannelIdOrderByVersionNumberDesc")) {
                            return original.findByChannelIdAndStatus((UUID) args[0], "published");
                        }
                        try {
                            return method.invoke(original, args);
                        } catch (InvocationTargetException failure) {
                            throw failure.getCause();
                        }
                    });
        }

        <T> T run(Supplier<T> operation) {
            var previous = active.get();
            active.set(true);
            try {
                return operation.get();
            } finally {
                if (previous == null) active.remove();
                else active.set(previous);
            }
        }
    }
}
