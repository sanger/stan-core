package uk.ac.sanger.sccp.stan.model;

import java.util.Arrays;
import java.util.Optional;

/**
 * Some information about the costing of a slide.
 */
public enum SlideCosting {
    Faculty, SGP, Warranty_replacement;

    public static Optional<SlideCosting> optForName(String name) {
        if (name==null) {
            return Optional.empty();
        }
        String sanitisedName = name.replace(" ","_");
        return Arrays.stream(SlideCosting.values())
                .filter(sc -> sc.name().equalsIgnoreCase(sanitisedName))
                .findAny();
    }
}
