package com.idleo.controlplane.scheduling.internal;

import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.sessions.GpuNeeds;
import com.idleo.controlplane.sessions.PriceCeilings;
import com.idleo.controlplane.sessions.RenterTerms;
import java.util.Comparator;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The server-set ceiling (ADR 0021): the scheduler's own free hosts, at any price, with enough GPU memory; the highest
 * of their prices. The booking that follows is matched by the same filters, so a ceiling chosen here always lets at
 * least one host take it.
 */
@Component
class FittingPrices implements PriceCeilings {

    private final CandidateFinder candidates;

    FittingPrices(CandidateFinder candidates) {
        this.candidates = candidates;
    }

    @Override
    public Optional<HourlyPrice> highestFitting(UUID renterId, GpuNeeds needs, RenterTerms terms) {
        return candidates.free(renterId, null, needs, terms).stream()
                .map(candidate -> terms.priceOf(candidate.price()))
                .max(Comparator.naturalOrder());
    }
}
