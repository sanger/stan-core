package uk.ac.sanger.sccp.stan.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import static uk.ac.sanger.sccp.utils.BasicUtils.startsWithIgnoreCase;

/**
 * Wrapper for various barcode validators, to consolidate several pieces of
 * "select the validator appropriate for the labware type" logic into one place
 * @author dr6
 */
@Service
public class BarcodeValidatorChooser {
    private final Validator<String> cytAssistBarcodeValidator, visiumLPBarcodeValidator, xeniumBarcodeValidator,
            tissueAdhesionBarcodeValidator, schottBarcodeValidator, externalBarcodeValidator;

    @Autowired
    public BarcodeValidatorChooser(@Qualifier("cytAssistBarcodeValidator") Validator<String> cytAssistBarcodeValidator,
                                   @Qualifier("visiumLPBarcodeValidator") Validator<String> visiumLPBarcodeValidator,
                                   @Qualifier("xeniumBarcodeValidator") Validator<String> xeniumBarcodeValidator,
                                   @Qualifier("tissueAdhesionBarcodeValidator") Validator<String> tissueAdhesionBarcodeValidator,
                                   @Qualifier("schottBarcodeValidator") Validator<String> schottBarcodeValidator,
                                   @Qualifier("externalBarcodeValidator") Validator<String> externalBarcodeValidator) {
        this.cytAssistBarcodeValidator = cytAssistBarcodeValidator;
        this.visiumLPBarcodeValidator = visiumLPBarcodeValidator;
        this.xeniumBarcodeValidator = xeniumBarcodeValidator;
        this.tissueAdhesionBarcodeValidator = tissueAdhesionBarcodeValidator;
        this.schottBarcodeValidator = schottBarcodeValidator;
        this.externalBarcodeValidator = externalBarcodeValidator;
    }

    /**
     * Gets a validator for the named labware type. Defaults to {@link #externalBarcodeValidator}
     * @param ltName labware type name
     * @return a validator for barcodes of the specified lw type
     */
    public Validator<String> validator(String ltName) {
        if (ltName != null) {
            if (startsWithIgnoreCase(ltName, "cytassist")) {
                return cytAssistBarcodeValidator;
            }
            if (ltName.equalsIgnoreCase("Visium LP")) {
                return visiumLPBarcodeValidator;
            }
            if (ltName.equalsIgnoreCase("Xenium")) {
                return xeniumBarcodeValidator;
            }
            if (ltName.equalsIgnoreCase("Tissue adhesion slide")) {
                return tissueAdhesionBarcodeValidator;
            }
            if (ltName.equalsIgnoreCase("Schott Nexterion slide H")) {
                return schottBarcodeValidator;
            }
        }
        return externalBarcodeValidator;
    }
}
