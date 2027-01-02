package com.shiroha.mmdskin.model.runtime;

import com.shiroha.mmdskin.model.port.ModelRepositoryExtensionPort;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** Composes multiple {@link ModelRepositoryExtensionPort} delegates without losing callbacks. */
public final class CompositeModelRepositoryExtension implements ModelRepositoryExtensionPort {
    private static final Logger logger = LogManager.getLogger();

    private final List<ModelRepositoryExtensionPort> delegates;

    public CompositeModelRepositoryExtension(ModelRepositoryExtensionPort... delegates) {
        List<ModelRepositoryExtensionPort> copy = new ArrayList<>();
        if (delegates != null) {
            for (ModelRepositoryExtensionPort delegate : delegates) {
                if (delegate != null) {
                    copy.add(delegate);
                }
            }
        }
        this.delegates = List.copyOf(copy);
    }

    @Override
    public Collection<ManagedModel> additionalLoadedModels() {
        if (delegates.isEmpty()) {
            return List.of();
        }
        List<ManagedModel> result = new ArrayList<>();
        for (ModelRepositoryExtensionPort delegate : delegates) {
            try {
                Collection<ManagedModel> models = delegate.additionalLoadedModels();
                if (models != null && !models.isEmpty()) {
                    result.addAll(models);
                }
            } catch (Exception e) {
                logger.warn("Repository extension failed in additionalLoadedModels: {}",
                        delegate.getClass().getName(), e);
            }
        }
        return result;
    }

    @Override
    public void onManagedModelDisposed(ManagedModel model) {
        for (ModelRepositoryExtensionPort delegate : delegates) {
            try {
                delegate.onManagedModelDisposed(model);
            } catch (Exception e) {
                logger.warn("Repository extension failed in onManagedModelDisposed: {}",
                        delegate.getClass().getName(), e);
            }
        }
    }

    @Override
    public void onRepositoryReloadAll() {
        for (ModelRepositoryExtensionPort delegate : delegates) {
            try {
                delegate.onRepositoryReloadAll();
            } catch (Exception e) {
                logger.warn("Repository extension failed in onRepositoryReloadAll: {}",
                        delegate.getClass().getName(), e);
            }
        }
    }
}
