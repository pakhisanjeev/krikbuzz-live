package com.krikbuzz.live.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record DeliveryOutcome(
        String kind,
        Integer runs,
        Integer runsBat,
        Integer runsExtra,
        String wicketType,
        Boolean runOutNonStriker
) {
    public static DeliveryOutcome run(int runs) {
        return new DeliveryOutcome("RUN", runs, null, null, null, null);
    }

    public static DeliveryOutcome wide(int runsExtra) {
        return new DeliveryOutcome("WD", null, null, runsExtra, null, null);
    }

    public static DeliveryOutcome noBall(int runsBat) {
        return new DeliveryOutcome("NB", null, runsBat, 1, null, null);
    }

    public static DeliveryOutcome bye(int runsExtra) {
        return new DeliveryOutcome("BYE", null, null, runsExtra, null, null);
    }

    public static DeliveryOutcome legBye(int runsExtra) {
        return new DeliveryOutcome("LB", null, null, runsExtra, null, null);
    }

    public static DeliveryOutcome wicket(String wicketType, int runsBat, boolean runOutNonStriker) {
        return new DeliveryOutcome("WICKET", null, runsBat, null, wicketType, runOutNonStriker);
    }

    public static DeliveryOutcome wicket(String wicketType) {
        return wicket(wicketType, 0, false);
    }

    public String normalizedKind() {
        return kind == null || kind.isBlank() ? "RUN" : kind.trim().toUpperCase();
    }
}
