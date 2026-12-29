package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.images.CheckedImages;
import com.idleo.controlplane.sessions.GpuNeeds;
import com.idleo.controlplane.sessions.JobNeeds;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
class CatalogNeeds implements JobNeeds {

    private final TemplateCatalog catalog;
    private final CheckedImages images;

    CatalogNeeds(TemplateCatalog catalog, CheckedImages images) {
        this.catalog = catalog;
        this.images = images;
    }

    @Override
    public List<Job> all() {
        return catalog.all().stream()
                .filter(template -> images.enabled() || !template.ownImage())
                .map(template -> new Job(
                        template.id(),
                        template.name(),
                        template.image(),
                        new GpuNeeds(
                                template.minVramMb(), SessionDisk.neededMb(template, 0), template.minMemoryMb(), null),
                        template.memoryMb()))
                .toList();
    }
}
