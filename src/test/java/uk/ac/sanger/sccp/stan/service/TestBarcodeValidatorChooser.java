package uk.ac.sanger.sccp.stan.service;

import org.junit.jupiter.api.*;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import uk.ac.sanger.sccp.utils.Zip;

import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertSame;

/** Test {@link BarcodeValidatorChooser} */
class TestBarcodeValidatorChooser {
    @Mock
    Validator<String> cytAssistBarcodeValidator, visiumLPBarcodeValidator, xeniumBarcodeValidator,
            tissueAdhesionBarcodeValidator, schottBarcodeValidator, externalBarcodeValidator;

    BarcodeValidatorChooser chooser;

    AutoCloseable mocking;

    @BeforeEach
    void setup() {
        mocking = MockitoAnnotations.openMocks(this);
        chooser = new BarcodeValidatorChooser(cytAssistBarcodeValidator, visiumLPBarcodeValidator,
                xeniumBarcodeValidator, tissueAdhesionBarcodeValidator, schottBarcodeValidator,
                externalBarcodeValidator);
    }

    @AfterEach
    void cleanup() throws Exception {
        mocking.close();
    }

    @Test
    void testValidator() {
        Stream<String> lwTypeNames = Stream.of("Cytassist", "Visium LP", "Xenium", "Tissue adhesion slide",
            "Schott Nexterion slide H", "Bananas");
        Stream<Validator<String>> expected = Stream.of(cytAssistBarcodeValidator, visiumLPBarcodeValidator, xeniumBarcodeValidator,
            tissueAdhesionBarcodeValidator, schottBarcodeValidator, externalBarcodeValidator);
        Zip.of(lwTypeNames, expected)
                .forEach((ltn, v) -> assertSame(v, chooser.validator(ltn)));
    }
}