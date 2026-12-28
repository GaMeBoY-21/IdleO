package com.idleo.controlplane.sessions;

import com.idleo.controlplane.AccountProfile;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.ExchangeRates;
import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.Matches;
import com.idleo.controlplane.Paise;
import com.idleo.controlplane.Problem;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A booking, and a quote for one (ADR 0019): the same body, checked by the same {@link SessionRequests}, so a request
 * that quotes cleanly books cleanly.
 *
 * @param maxPricePaisePerMin the most a minute the renter will pay; left out, the server uses the highest price among
 *     the GPUs that fit right now and refuses with no-gpu-free when none does
 *     (ADR 0021). Paise, so only for a renter who pays in INR
 * @param maxPricePerHour the same an hour, in minor units of the renter's currency (ADR 0066); at most one of the two
 * @param maxSpendPaise the most it may cost, in minor units of the renter's currency
 * @param hostsIn where its host may be: {@code anywhere} (the default), {@code my-country} or {@code eu}
 * @param fxQuoteId the rates the renter was quoted: booking is refused with rates-changed once they aren't the current ones,
 *     so nobody pays by a rate they didn't see; left out, the current ones
 * @param params the template's parameters by name, as GET /v1/templates describes them; a preset's values, then the
 *     defaults, fill the rest
 * @param presets the option chosen for each of the template's preset questions, by question name; left out, a
 *     question takes its default option
 * @param inputs what the renter brings, by the template's input names (ADR 0022)
 * @param imageId the renter's own image to run, checked first, for a template that runs one (ADR 0042); left out for
 *     every other template
 * @param internet what the job reaches on the internet (ADR 0081); left out, the package and model sites
 * @param gpu the laptop to rent, by its id in {@code GET /v1/gpus} (ADR 0087): that one or none; left out, the server
 *     chooses among those that fit
 * @param gpuPricePerHour the price an hour the renter saw for it, in minor units of their currency: booking needs it with
 *     {@code gpu} and is refused with gpu-price-changed when it isn't the price now
 * @param ifLost if the laptop goes offline while the job runs: {@code move} it to one with as much GPU memory at the same
 *     price or less (the default), or {@code stop} and keep what it saved, never to be run a second time
 * @param restartable whether the job may start again from the beginning on another laptop when it has saved no
 *     checkpoint (ADR 0095). Left out: yes for a service whose code is ours, no for the renter's own code or image
 * @param secrets the renter's own secrets the job gets, by name (ADR 0088), at most 10; left out, none
 */
public record CreateSessionRequest(
        @NotBlank String templateId,
        @Nullable @Min(1) Integer maxPricePaisePerMin,
        @NotNull @Min(1) Long maxSpendPaise,
        @Nullable @Min(1) Integer vramNeededMb,
        @Nullable @Min(1) Integer maxRuntimeSeconds,

        @Nullable
        @Schema(
                description = "The template's parameters by name: strings, numbers and booleans. Never put "
                        + "secrets here.",
                additionalPropertiesSchema = ParamValue.class)
        Map<String, Object> params,

        @Nullable Map<String, String> presets,

        @Nullable Map<String, @Valid SessionInput> inputs,

        @Nullable UUID imageId,
        @Nullable @Min(1) Long maxPricePerHour,

        @Nullable @Schema(allowableValues = {"anywhere", "my-country", "eu"}) @Matches("anywhere|my-country|eu")
        String hostsIn,

        @Nullable UUID fxQuoteId,

        @Nullable @Valid Internet internet,

        @Nullable UUID gpu,
        @Nullable @Min(1) Long gpuPricePerHour,

        @Nullable @Schema(allowableValues = {"move", "stop"}) @Matches("move|stop")
        String ifLost,

        @Nullable List<@Valid SecretUse> secrets,
        @Nullable Boolean restartable) {

    /** Everything from before a renter said whether the job may start again. */
    public CreateSessionRequest(
            String templateId,
            @Nullable Integer maxPricePaisePerMin,
            Long maxSpendPaise,
            @Nullable Integer vramNeededMb,
            @Nullable Integer maxRuntimeSeconds,
            @Nullable Map<String, Object> params,
            @Nullable Map<String, String> presets,
            @Nullable Map<String, SessionInput> inputs,
            @Nullable UUID imageId,
            @Nullable Long maxPricePerHour,
            @Nullable String hostsIn,
            @Nullable UUID fxQuoteId,
            @Nullable Internet internet,
            @Nullable UUID gpu,
            @Nullable Long gpuPricePerHour,
            @Nullable String ifLost,
            @Nullable List<SecretUse> secrets) {
        this(
                templateId,
                maxPricePaisePerMin,
                maxSpendPaise,
                vramNeededMb,
                maxRuntimeSeconds,
                params,
                presets,
                inputs,
                imageId,
                maxPricePerHour,
                hostsIn,
                fxQuoteId,
                internet,
                gpu,
                gpuPricePerHour,
                ifLost,
                secrets,
                null);
    }

    /** Everything from before a renter picked the GPU. */
    public CreateSessionRequest(
            String templateId,
            @Nullable Integer maxPricePaisePerMin,
            Long maxSpendPaise,
            @Nullable Integer vramNeededMb,
            @Nullable Integer maxRuntimeSeconds,
            @Nullable Map<String, Object> params,
            @Nullable Map<String, String> presets,
            @Nullable Map<String, SessionInput> inputs,
            @Nullable UUID imageId,
            @Nullable Long maxPricePerHour,
            @Nullable String hostsIn,
            @Nullable UUID fxQuoteId,
            @Nullable Internet internet) {
        this(
                templateId,
                maxPricePaisePerMin,
                maxSpendPaise,
                vramNeededMb,
                maxRuntimeSeconds,
                params,
                presets,
                inputs,
                imageId,
                maxPricePerHour,
                hostsIn,
                fxQuoteId,
                internet,
                null,
                null,
                null,
                null);
    }

    /** Everything from before a renter chose what a job reaches. */
    public CreateSessionRequest(
            String templateId,
            @Nullable Integer maxPricePaisePerMin,
            Long maxSpendPaise,
            @Nullable Integer vramNeededMb,
            @Nullable Integer maxRuntimeSeconds,
            @Nullable Map<String, Object> params,
            @Nullable Map<String, String> presets,
            @Nullable Map<String, SessionInput> inputs,
            @Nullable UUID imageId,
            @Nullable Long maxPricePerHour,
            @Nullable String hostsIn,
            @Nullable UUID fxQuoteId) {
        this(
                templateId,
                maxPricePaisePerMin,
                maxSpendPaise,
                vramNeededMb,
                maxRuntimeSeconds,
                params,
                presets,
                inputs,
                imageId,
                maxPricePerHour,
                hostsIn,
                fxQuoteId,
                null);
    }

    /** Everything from before there were currencies and countries. */
    public CreateSessionRequest(
            String templateId,
            @Nullable Integer maxPricePaisePerMin,
            Long maxSpendPaise,
            @Nullable Integer vramNeededMb,
            @Nullable Integer maxRuntimeSeconds,
            @Nullable Map<String, Object> params,
            @Nullable Map<String, String> presets,
            @Nullable Map<String, SessionInput> inputs,
            @Nullable UUID imageId) {
        this(
                templateId,
                maxPricePaisePerMin,
                maxSpendPaise,
                vramNeededMb,
                maxRuntimeSeconds,
                params,
                presets,
                inputs,
                imageId,
                null,
                null,
                null);
    }

    /** The price the renter saw for the GPU they picked; null when they gave none. */
    public @Nullable HourlyPrice shownPrice(AccountProfile renter) {
        if (gpu == null && gpuPricePerHour != null) {
            throw ApiProblem.invalid("gpuPricePerHour", "is the price of the GPU you picked: name it in gpu.");
        }
        return gpuPricePerHour == null ? null : new HourlyPrice(renter.money(gpuPricePerHour));
    }

    /** The renter's own maximum price, in their currency; null when they leave it to the server. */
    public @Nullable HourlyPrice maxPrice(AccountProfile renter) {
        if (gpu != null && (maxPricePerHour != null || maxPricePaisePerMin != null)) {
            throw ApiProblem.invalid(
                    maxPricePerHour != null ? "maxPricePerHour" : "maxPricePaisePerMin",
                    "leave this out with gpu: you pay the price of the GPU you picked.");
        }
        if (maxPricePerHour != null && maxPricePaisePerMin != null) {
            throw ApiProblem.invalid("maxPricePerHour", "give a maximum an hour or a minute, not both.");
        }
        if (maxPricePerHour != null) {
            return new HourlyPrice(renter.money(maxPricePerHour));
        }
        if (maxPricePaisePerMin == null) {
            return null;
        }
        if (!renter.currency().equals(Paise.INR)) {
            throw ApiProblem.invalid(
                    "maxPricePaisePerMin", "a price in paise is for a renter who pays in INR; give maxPricePerHour.");
        }
        return HourlyPrice.ofPaisePerMinute(maxPricePaisePerMin);
    }

    /** What the booking is priced and placed by; refused when the rates it was quoted have changed. */
    public RenterTerms terms(AccountProfile renter, ExchangeRates rates) {
        var quote = rates.current(renter.currency());
        if (fxQuoteId != null && !fxQuoteId.equals(quote.id())) {
            throw ApiProblem.of(Problem.RATES_CHANGED, "Exchange rates changed since this was quoted. Quote it again.");
        }
        return new RenterTerms(quote, hostsIn == null ? HostsIn.ANYWHERE : HostsIn.of(hostsIn), renter.country());
    }

    /**
     * One input: exactly one of a ready upload of the renter's, or an https link the job fetches itself inside its
     * sandbox.
     */
    public record SessionInput(
            @Nullable UUID uploadId, @Nullable String url) {}

    /**
     * What a job reaches on the internet (ADR 0081): only sites it looks up by name, never an address it was given.
     *
     * @param mode {@code packages} (the default): the package and model sites (PyPI, Hugging Face, GitHub, PyTorch's,
     *     NVIDIA's and conda's), the inputs' sites, and {@code sites}; {@code none}: only the inputs' sites
     * @param sites up to 10 more sites, with {@code packages}: a name such as {@code example.org}, or {@code *.} and one
     *     level, such as {@code *.example.org}; never an address or a whole public suffix
     */
    public record Internet(
            @Nullable @Schema(allowableValues = {"packages", "none"}) @Matches("packages|none")
            String mode,

            @Nullable List<String> sites) {}

    /**
     * One of the renter's secrets, for this job (ADR 0088): a file it reads at {@code /run/secrets/<name>}.
     *
     * @param name one saved on Account, Secrets; its value never appears in a booking
     * @param variable also as an environment variable of the same name; false when left out
     */
    public record SecretUse(@NotBlank String name, @Nullable Boolean variable) {}

    /** A parameter's value. */
    @Schema(types = {"string", "integer", "number", "boolean"})
    public interface ParamValue {}
}
