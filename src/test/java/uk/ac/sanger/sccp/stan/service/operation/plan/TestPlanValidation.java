package uk.ac.sanger.sccp.stan.service.operation.plan;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import uk.ac.sanger.sccp.stan.EntityFactory;
import uk.ac.sanger.sccp.stan.model.*;
import uk.ac.sanger.sccp.stan.repo.*;
import uk.ac.sanger.sccp.stan.request.plan.*;
import uk.ac.sanger.sccp.stan.service.Validator;
import uk.ac.sanger.sccp.stan.service.sanitiser.Sanitiser;
import uk.ac.sanger.sccp.utils.UCMap;

import java.util.*;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static java.util.stream.Collectors.toList;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.*;
import static uk.ac.sanger.sccp.stan.EntityFactory.nullableObjToList;
import static uk.ac.sanger.sccp.stan.Matchers.assertProblem;
import static uk.ac.sanger.sccp.stan.Matchers.eqCi;
import static uk.ac.sanger.sccp.utils.BasicUtils.nullOrEmpty;

/**
 * Tests {@link PlanValidationImp}
 * @author dr6
 */
public class TestPlanValidation {
    @Mock
    private LabwareRepo mockLabwareRepo;
    @Mock
    private LabwareTypeRepo mockLabwareTypeRepo;
    @Mock
    private OperationTypeRepo mockOpTypeRepo;
    @Mock
    private Validator<String> mockVisiumValidator;
    @Mock
    private Validator<String> mockXeniumValidator;
    @Mock
    private Validator<String> mockTissueAdhesionBarcodeValidator;
    @Mock
    private Validator<String> mockLotValidator;
    @Mock
    private Sanitiser<String> mockThicknessSanitiser;

    private AutoCloseable mocking;

    @BeforeEach
    void setup() {
        mocking = MockitoAnnotations.openMocks(this);
    }

    @AfterEach
    void cleanup() throws Exception {
        mocking.close();
    }

    private PlanValidationImp makeValidation(PlanRequest request) {
        return spy(new PlanValidationImp(request, mockLabwareRepo, mockLabwareTypeRepo,
                mockOpTypeRepo, mockVisiumValidator, mockXeniumValidator, mockTissueAdhesionBarcodeValidator,
                mockLotValidator, mockThicknessSanitiser));
    }

    @Test
    public void testValidate() {
        PlanRequest request = new PlanRequest();
        PlanValidationImp validation = makeValidation(request);
        final OperationType opType = new OperationType(1, "Stir fry");
        doReturn(opType).when(validation).validateOperation();
        Labware lw = EntityFactory.getTube();
        UCMap<Labware> sourceLwMap = UCMap.from(Labware::getBarcode, lw);
        doReturn(sourceLwMap).when(validation).validateSources(any());
        doNothing().when(validation).validateDestinations(sourceLwMap);
        doNothing().when(validation).validateThickness();

        assertSame(validation.validate(), validation.problems);

        verify(validation).validateOperation();
        verify(validation).validateSources(opType);
        verify(validation).validateDestinations(sourceLwMap);
        verify(validation).validateThickness();
    }

    @Test
    public void testValidateOperation() {
        OperationType sectionOpType = EntityFactory.makeOperationType("Section", null, OperationTypeFlag.SOURCE_IS_BLOCK);
        OperationType registerOpType = EntityFactory.makeOperationType("Register", null, OperationTypeFlag.IN_PLACE);
        final List<OperationType> opTypes = List.of(sectionOpType, registerOpType);
        when(mockOpTypeRepo.findByName(anyString())).then(invocation -> {
            final String name = invocation.getArgument(0);
            return opTypes.stream()
                    .filter(t -> name.equalsIgnoreCase(t.getName()))
                    .findAny();
        });

        Object[] testData = {
                null, null, "No operation type specified.",
                "", null, "No operation type specified.",
                "Bananas", null, "Unknown operation type: Bananas",
                registerOpType.getName(), registerOpType, "You cannot prelabel for operation type Register.",
                sectionOpType.getName(), sectionOpType, null
        };

        for (int i = 0; i < testData.length; i += 3) {
            PlanRequest request = new PlanRequest();
            request.setOperationType((String) testData[i]);
            PlanValidationImp validation = makeValidation(request);
            assertEquals(validation.validateOperation(), testData[i+1]);
            String problem = (String) testData[i+2];
            if (problem==null) {
                assertThat(validation.problems).isEmpty();
            } else {
                assertThat(validation.problems).containsOnly(problem);
            }
        }
    }

    @ParameterizedTest
    @CsvSource({",visium,false,",
                "bc,visium,true,",
                "bc,visium,false,Unexpected barcode supplied for new labware of type visium.",
                ",visium,true,No barcode supplied for new labware of type visium.",
                "bc*,visium,true,Bad barcode: bc*",
                "bc*,xenium,true,Bad barcode: bc*",
                "bc*,tissue adhesion slide,true,Bad barcode: bc*",
    })
    public void testValidatePrebarcode(String barcode, String ltName, boolean prebarcoded,
                                       String expectedProblem) {
        var val = makeValidation(new PlanRequest());
        LabwareType lt = new LabwareType();
        lt.setName(ltName);
        lt.setPrebarcoded(prebarcoded);
        boolean gotBarcode = !nullOrEmpty(barcode);
        boolean xenium = ltName.equalsIgnoreCase("xenium");
        boolean tas = ltName.equalsIgnoreCase("tissue adhesion slide");
        Validator<String> bcval = (xenium ? mockXeniumValidator : tas ? mockTissueAdhesionBarcodeValidator : mockVisiumValidator);
        if (prebarcoded && gotBarcode) {
            when(bcval.validate(anyString(), any())).then(invocation -> {
                String bc = invocation.getArgument(0);
                if (bc.indexOf('*') < 0) {
                    return true;
                }
                Consumer<String> prob = invocation.getArgument(1);
                prob.accept("Bad barcode: " + bc);
                return false;
            });
        }

        val.validatePrebarcode(barcode, lt);
        if (expectedProblem==null) {
            assertThat(val.problems).isEmpty();
        } else {
            assertThat(val.problems).containsOnly(expectedProblem);
        }
        if (prebarcoded && gotBarcode) {
            verify(bcval).validate(eq(barcode), any());
        }
    }

    @ParameterizedTest
    @MethodSource("sourcesData")
    public void testValidateSources(Object sourceBarcodes, Object sourceAddresses, Integer sampleId, Integer sectioningOrder,
                                    Labware existingLabware, OperationType opType, Object expectedProblems) {
        when(mockLabwareRepo.findByBarcode(any())).thenReturn(Optional.empty());
        if (existingLabware!=null) {
            doReturn(Optional.of(existingLabware))
                    .when(mockLabwareRepo).findByBarcode(eqCi(existingLabware.getBarcode()));
        }
        Stream<String> sourceBarcodeStream = toStream(sourceBarcodes);
        Iterator<Address> sourceAddressIter = toIterator(sourceAddresses);
        List<PlanRequestAction> prActions = sourceBarcodeStream
                    .map(bc -> new PlanRequestAction(
                            new Address(1, 1), sampleId,
                            new PlanRequestSource(bc, sourceAddressIter.hasNext() ? sourceAddressIter.next() : null), null)
                    )
                    .collect(toList());
        if (sectioningOrder != null) {
            prActions.forEach(a -> a.setSectioningOrder(sectioningOrder));
        }

        PlanRequest request = new PlanRequest(
                opType.getName(),
                List.of(new PlanRequestLabware("Tube", null, prActions))
        );

        PlanValidationImp validation = makeValidation(request);
        Map<String, Labware> result = validation.validateSources(opType);

        assertProblems(expectedProblems, validation.problems);
        if (existingLabware!=null) {
            assertThat(result).containsEntry(existingLabware.getBarcode(), existingLabware).hasSize(1);
        }
    }

    @Test
    public void testValidateSourcesNoLabware() {
        PlanRequest request = new PlanRequest("Section", List.of());
        PlanValidationImp validation = makeValidation(request);
        validation.validateSources(EntityFactory.makeOperationType("Section", null));
        assertThat(validation.problems).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("actionsData")
    public void testCheckActions(String barcode, String ltName, Object planRequestActions, Layout layout, Object expectedProblems) {
        final List<PlanRequestAction> placs = nullableObjToList(planRequestActions);
        PlanRequestLabware prlw = new PlanRequestLabware(ltName, barcode, placs);

        PlanValidationImp validation = makeValidation(new PlanRequest());
        validation.checkActions(prlw, layout);

        assertProblems(expectedProblems, validation.problems);
    }

    @ParameterizedTest
    @ValueSource(booleans={false,true})
    void testCheckSlotGroups(boolean ok) {
        final Address A1 = new Address(1,1), A2 = new Address(1,2), A3 = new Address(1,3);
        PlanRequestSource prs = new PlanRequestSource("STAN-0", A1);
        List<PlanRequestAction> pras = List.of(
                new PlanRequestAction(A1, 1, prs, null),
                new PlanRequestAction(A1, 2, prs, null),
                new PlanRequestAction(A1, 3, prs, null)
        );
        pras.get(0).setAddresses(List.of(A1,A2));
        pras.get(1).setAddresses(List.of(A1,A2));
        pras.get(2).setAddresses(ok ? List.of(A3) : List.of(A1, A3));
        PlanRequestLabware prlw = new PlanRequestLabware("Tube", "STAN-1", pras);
        final String problem = ok ? null : "There are overlapping slot groups given for labware STAN-1.";
        PlanRequest request = new PlanRequest("opname", List.of(prlw));
        PlanValidationImp validation = makeValidation(request);
        validation.checkSlotGroups(prlw);
        assertProblems(problem, validation.problems);
    }

    @ParameterizedTest
    @MethodSource("destinationData")
    public void testValidateDestinations(Object planRequestLabware,
                                         List<LabwareType> labwareTypes, Object expectedProblems,
                                         Boolean dividedLayout) {
        PlanRequest request = new PlanRequest("opType", nullableObjToList(planRequestLabware));

        PlanValidationImp validation = makeValidation(request);
        doNothing().when(validation).checkActions(any(), any());
        doNothing().when(validation).checkSlotGroups(any());
        doNothing().when(validation).validateLotAndCostings(any());
        doNothing().when(validation).validatePrebarcode(any(), any());

        when(mockLabwareTypeRepo.findByName(anyString())).thenReturn(Optional.empty());
        if (labwareTypes!=null && !labwareTypes.isEmpty()) {
            labwareTypes.forEach(lt ->
                    doReturn(Optional.of(lt)).when(mockLabwareTypeRepo).findByName(eqCi(lt.getName()))
            );
        }

        UCMap<LabwareType> ltMap = request.getLabware().stream()
                .flatMap(rl -> mockLabwareTypeRepo.findByName(rl.getLabwareType()).stream())
                .distinct()
                .collect(UCMap.toUCMap(LabwareType::getName));

        if (request.getLabware().stream().anyMatch(lw -> "extant".equalsIgnoreCase(lw.getBarcode()))) {
            when(mockLabwareRepo.existsByBarcode(eqCi("extant"))).thenReturn(true);
        }
        Labware lw = EntityFactory.getTube();
        UCMap<Labware> sourceLwMap = UCMap.from(Labware::getBarcode, lw);
        if (dividedLayout!=null) {
            doReturn(dividedLayout).when(validation).hasDividedLayout(any(), any(), any(), anyInt());
        }
        Layout layout = new Layout(4,2);
        doReturn(layout).when(validation).checkLayout(any(), any(), any());

        validation.validateDestinations(sourceLwMap);
        if (!request.getLabware().isEmpty()) {
            verify(validation).validateLotAndCostings(ltMap);
        }
        if (dividedLayout==null) {
            verify(validation, never()).hasDividedLayout(any(), any(), any(), anyInt());
        } else {
            assert labwareTypes!=null;
            UCMap<LabwareType> adhLts = labwareTypes.stream()
                    .filter(lwt -> lwt.getLabelType()!=null && "adh".equalsIgnoreCase(lwt.getLabelType().getName()))
                    .collect(UCMap.toUCMap(LabwareType::getName));
            List<PlanRequestLabware> adhPrls = request.getLabware().stream()
                    .filter(prl -> adhLts.get(prl.getLabwareType())!=null)
                    .toList();
            verify(validation, times(adhPrls.size())).hasDividedLayout(any(), any(), any(), anyInt());
            for (PlanRequestLabware prl : adhPrls) {
                final LabwareType lt = adhLts.get(prl.getLabwareType());
                verify(validation).checkLayout(lt, prl.getNumRows(), prl.getNumColumns());
                verify(validation).hasDividedLayout(sourceLwMap, prl, layout, 1);
            }
        }

        assertProblems(expectedProblems, validation.problems);

        if (expectedProblems==null) {
            verify(validation, times(request.getLabware().size())).checkActions(any(), any());
            verify(validation, times(request.getLabware().size())).checkSlotGroups(any());
            verify(validation, times(request.getLabware().size()))
                    .validatePrebarcode(any(), isNotNull());
            for (PlanRequestLabware prlw : request.getLabware()) {
                if (prlw.getBarcode()!=null) {
                    verify(validation).validatePrebarcode(eq(prlw.getBarcode()), isNotNull());
                }
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans={false,true})
    public void testValidateThickness(boolean ok) {
        when(mockThicknessSanitiser.sanitise(any(), any())).then(invocation -> {
            String string = invocation.getArgument(1);
            if (string.indexOf('!')>=0) {
                Collection<String> problems = invocation.getArgument(0);
                problems.add("Bad value: "+string);
                return null;
            }
            return string.trim();
        });
        String[] thicknesses = {
                "  1.5 ", "2.0", "  3", null, "   ", "4  ",
        };
        String[] expectedThicknesses = {
                "1.5", "2.0", "3", null, null, "4",
        };
        if (!ok) {
            thicknesses[1] = "2.0!";
            thicknesses[5] = "4!";
            expectedThicknesses[1] = null;
            expectedThicknesses[5] = null;
        }
        List<PlanRequestAction> pras = Arrays.stream(thicknesses)
                .map(th -> new PlanRequestAction(null, 0, null, th))
                .toList();
        List<PlanRequestLabware> prlw = List.of(
                new PlanRequestLabware(null, null, pras.subList(0,2)),
                new PlanRequestLabware(null, null, pras.subList(2,6))
        );
        PlanRequest request = new PlanRequest("opname", prlw);
        PlanValidationImp validation = makeValidation(request);
        validation.validateThickness();
        if (ok) {
            assertThat(validation.problems).isEmpty();
        } else {
            assertThat(validation.problems).containsExactlyInAnyOrder("Bad value: 2.0!", "Bad value: 4!");
        }
        assertThat(pras.stream().map(PlanRequestAction::getSampleThickness)).containsExactly(expectedThicknesses);
    }

    @ParameterizedTest
    @MethodSource("validateLotAndCostingsArgs")
    public void testValidateLotAndCostings(List<String> expectedProblems, List<PlanRequestLabware> prs,
                                           UCMap<LabwareType> ltMap) {
        when(mockLotValidator.validate(any(), any())).then(invocation -> {
            String string = invocation.getArgument(0);
            if (string.indexOf('!') < 0) {
                return true;
            }
            Consumer<String> pc = invocation.getArgument(1);
            pc.accept("Bad lot: "+string);
            return false;
        });
        var val = makeValidation(new PlanRequest("Hello", prs));
        val.validateLotAndCostings(ltMap);
        assertProblems(expectedProblems, val.problems);
    }

    static Stream<Arguments> validateLotAndCostingsArgs() {
        final String vis1 = "Visium LP", vis2 = "Visium TO", nonvis1 = "Can", nonvis2 = "Bowl";
        UCMap<LabwareType> ltMap = Stream.of(vis1, vis2, nonvis1, nonvis2)
                .map(name -> EntityFactory.makeLabwareType(1, 1, name))
                .collect(UCMap.toUCMap(LabwareType::getName));
        return Arrays.stream(new Object[][]{
                {prl(vis1, "lot1", SlideCosting.SGP), prl(vis2, "lot2", SlideCosting.Faculty),
                        prl(nonvis1, null, null), prl(nonvis2, "", null),
                        prl("Bananas", null, null),
                        prl("Bananas", "Alpha!", SlideCosting.SGP)},
                {prl("Bananas", null, null)},
                {prl(vis1, null, SlideCosting.SGP), prl(vis2, "", SlideCosting.Faculty),
                        "Lot number required for labware types: [Visium LP, Visium TO]"},
                {prl(vis1, "lot1", null), prl(vis2, "lot2", null),
                        "Costing required for labware types: [Visium LP, Visium TO]"},
                {prl(vis1, "Hi!", SlideCosting.SGP), "Bad lot: Hi!"},
                {prl(nonvis1, "lot1", null), prl(nonvis2, "lot2", null),
                        "Lot number not expected for labware types: [Can, Bowl]"},
                {prl(nonvis1, null, SlideCosting.SGP), prl(nonvis2, null, SlideCosting.Faculty),
                        "Costing not expected for labware types: [Can, Bowl]"},
                {prl(vis1, null, null),  prl(nonvis1, "mylot", SlideCosting.SGP),
                        "Lot number required for labware type: [Visium LP]",
                        "Costing required for labware type: [Visium LP]",
                        "Lot number not expected for labware type: [Can]",
                        "Costing not expected for labware type: [Can]"},
        }).map(arr -> Arguments.of(typeFilterToList(arr, String.class),
                typeFilterToList(arr, PlanRequestLabware.class), ltMap));
    }


    static <G, S extends G> List<S> typeFilterToList(G[] items, Class<S> subtype) {
        return Arrays.stream(items).filter(subtype::isInstance).map(subtype::cast).collect(toList());
    }

    static PlanRequestLabware prl(String ltName, String lot, SlideCosting costing) {
        PlanRequestLabware prl = new PlanRequestLabware();
        prl.setLabwareType(ltName);
        prl.setLotNumber(lot);
        prl.setCosting(costing);
        return prl;
    }

    @ParameterizedTest
    @MethodSource("hasDividedLayoutData")
    public void testHasDividedLayout(UCMap<Labware> sourceLwMap, PlanRequestLabware prl, Layout layout,
                                     int rowsPerGroup, boolean expected) {
        PlanRequest request = new PlanRequest("opType", List.of(prl));
        PlanValidationImp validation = makeValidation(request);
        assertEquals(expected, validation.hasDividedLayout(sourceLwMap, prl, layout, rowsPerGroup));
    }

    @ParameterizedTest
    @MethodSource("checkLayoutData")
    public void testCheckLayout(LabwareType lt, Integer numRows, Integer numColumns, Object expected) {
        Layout expectedLayout = null;
        String expectedProblem = null;
        if (expected instanceof Layout ly) {
            expectedLayout = ly;
        } else {
            expectedProblem = (String) expected;
        }
        PlanValidationImp validation = makeValidation(new PlanRequest());

        assertEquals(expectedLayout, validation.checkLayout(lt, numRows, numColumns));
        assertProblem(validation.problems, expectedProblem);
    }

    static Stream<Arguments> sourcesData() {
        Sample sample = EntityFactory.getSample();
        int sectionSampleId = sample.getId();
        int blockSampleId = sectionSampleId + 50;
        Sample blockSample = Sample.newBlock(blockSampleId, sample.getTissue(), EntityFactory.getBioState(), 0);
        LabwareType lt = EntityFactory.getTubeType();
        Labware block = EntityFactory.makeEmptyLabware(lt);
        Slot blockSlot = block.getFirstSlot();
        blockSlot.getSamples().add(blockSample);

        Labware nonBlock = EntityFactory.makeEmptyLabware(lt);
        nonBlock.getFirstSlot().getSamples().add(sample);

        Labware destroyedLw = EntityFactory.makeLabware(lt, sample);
        destroyedLw.setDestroyed(true);

        Labware releasedLw = EntityFactory.makeLabware(lt, sample);
        releasedLw.setReleased(true);

        Labware discardedLw = EntityFactory.makeLabware(lt, sample);
        discardedLw.setDiscarded(true);

        Address A1 = new Address(1,1);

        OperationType sectionOpType = EntityFactory.makeOperationType("Section", null, OperationTypeFlag.SOURCE_IS_BLOCK);
        OperationType nonSectionOpType = mock(OperationType.class);
        when(nonSectionOpType.getName()).thenReturn("Nonsection");
        when(nonSectionOpType.canPrelabel()).thenReturn(true);
        when(nonSectionOpType.canCreateSection()).thenReturn(false);
        OperationType otherOpType = EntityFactory.makeOperationType("Other", null);

        return Stream.of(
                Arguments.of(List.of(), List.of(), null, 1, null, sectionOpType, null),
                Arguments.of(block.getBarcode(), A1, blockSampleId, 1, block, sectionOpType, null),
                Arguments.of(block.getBarcode(), null, blockSampleId, 1, block, sectionOpType, null),
                Arguments.of(nonBlock.getBarcode(), null, sectionSampleId, 1, nonBlock, otherOpType, null),

                Arguments.of(List.of(block.getBarcode(), block.getBarcode()), List.of(A1, A1), blockSampleId, 1, block, sectionOpType, "Repeated sectioning order: 1 from sample "+ blockSampleId+"."),
                Arguments.of(block.getBarcode(), A1, blockSampleId, null, block, sectionOpType, "Missing sectioning order."),
                Arguments.of(destroyedLw.getBarcode(), A1, sectionSampleId, 1, destroyedLw, otherOpType, "Labware already destroyed: ["+destroyedLw.getBarcode()+"]"),
                Arguments.of(releasedLw.getBarcode(), A1, sectionSampleId, 1, releasedLw, otherOpType, "Labware already released: ["+releasedLw.getBarcode()+"]"),
                Arguments.of(discardedLw.getBarcode(), A1, sectionSampleId, 1, discardedLw, otherOpType, "Labware already discarded: ["+discardedLw.getBarcode()+"]"),
                Arguments.of(null, A1, blockSampleId, 1, null, sectionOpType, "Missing source barcode."),
                Arguments.of("", A1, blockSampleId, 1, null, sectionOpType, "Missing source barcode."),
                Arguments.of("404", A1, blockSampleId, 1, null, sectionOpType, "Unknown labware barcode: [404]"),
                Arguments.of(block.getBarcode(), new Address(2,3), blockSampleId, 1, block, sectionOpType,
                        "Labware "+block.getBarcode()+" ("+lt.getName()+") has no slot at address B3."),
                Arguments.of(block.getBarcode(), null, blockSampleId+1, 1, block, sectionOpType,
                        "Slot A1 of labware "+block.getBarcode()+" does not contain a sample with ID "+(blockSampleId+1)+"."),
                Arguments.of(block.getBarcode(), null, blockSampleId, 1, block, nonSectionOpType,
                        "Operation Nonsection cannot create a section of sample "+blockSampleId+"."),
                Arguments.of(nonBlock.getBarcode(), null, sectionSampleId, 1, nonBlock, sectionOpType,
                        "Source "+nonBlock.getBarcode()+",A1 is not a block for operation "+sectionOpType.getName()+"."),
                Arguments.of(List.of("404", "404"), List.of(), blockSampleId, 1, null, sectionOpType, "Unknown labware barcode: [404]"),
                Arguments.of(List.of("404", "405"), List.of(), blockSampleId, 1, null, sectionOpType, "Unknown labware barcodes: [404, 405]")
        );
    }

    /** @see #testCheckActions */
    static Stream<Arguments> actionsData() {
        Layout layout = new Layout(1,2);
        final Address A1 = new Address(1,1);
        final Address A2 = new Address(1,2);
        PlanRequestSource src = new PlanRequestSource("STAN-000", A1);
        PlanRequestSource srcAlt = new PlanRequestSource("stan-100", A1);

        return Stream.of(
                Arguments.of("STAN-100", null, List.of(
                        new PlanRequestAction(A1, 5, src, null),
                        new PlanRequestAction(A2, 4, src, null)),
                        layout, null),
                Arguments.of(null, null, List.of(
                        new PlanRequestAction(A1, 4, src, null),
                        new PlanRequestAction(A2, 4, src, null)),
                        layout, null),

                Arguments.of("STAN-100", null, List.of(), layout, "No actions specified for labware STAN-100."),
                Arguments.of(null, "lt", List.of(), layout, "No actions specified for labware of type lt."),
                Arguments.of(null, null, List.of(), null, "No actions specified for labware of unspecified type."),
                //Duplicate actions
                Arguments.of("STAN-100", null, List.of(new PlanRequestAction(A1, 4, src, null),
                        new PlanRequestAction(A1, 4, src, null),
                        new PlanRequestAction(A2, 4, srcAlt, null)),
                        layout, "Duplicate actions transfer sample ID 4 into slot A1 of labware STAN-100."),
                //Duplicate actions from a non-block source without a barcode
                Arguments.of(null, "lt", List.of(new PlanRequestAction(A1, 4, src, null),
                        new PlanRequestAction(A1, 4, src, null),
                        new PlanRequestAction(A2, 4, src, null)),
                        layout, "Duplicate actions transfer sample ID 4 into slot A1 of labware of type lt."),
                //Non-duplicate actions into the same slot
                Arguments.of("STAN-100", null, List.of(new PlanRequestAction(A1, 4, src, null),
                        new PlanRequestAction(A1, 5, src, null)),
                        layout, null),
                Arguments.of("STAN-100", null, new PlanRequestAction(null, 4, src, null), layout,
                        "Missing destination address."),
                Arguments.of(null, null, new PlanRequestAction(null, 4, src, null), layout,
                        "Missing destination address."),
                Arguments.of("STAN-100", "lt", new PlanRequestAction(new Address(2,4), 4, src, null), layout,
                        "Invalid address given for Layout(1,2): [B4]"),
                Arguments.of(null, "lt", new PlanRequestAction(new Address(4,7), 4, src, null), layout,
                        "Invalid address given for Layout(1,2): [D7]")
        );
    }

    static Stream<Arguments> destinationData() {
        LabwareType lt = EntityFactory.getTubeType();
        String ltName = lt.getName();
        LabwareType preLt = new LabwareType(2, "pre", 1, 1, EntityFactory.getLabelType(), true);
        String preName = preLt.getName();
        LabelType adhLabel = new LabelType(100, "adh");
        LabwareType adhLt = new LabwareType(200, "Visium ADH", 4, 2, adhLabel, false);
        List<LabwareType> lts = List.of(lt, preLt, adhLt);
        List<PlanRequestAction> noActions = List.of();

        return Stream.of(
                Arguments.of(List.of(new PlanRequestLabware(ltName, null, noActions),
                        new PlanRequestLabware(ltName, null, noActions),
                        new PlanRequestLabware(preName, "SPECIALBARCODE", noActions)),
                        lts, null, null),
                Arguments.of(List.of(new PlanRequestLabware(adhLt.getName(), null, noActions),
                        new PlanRequestLabware(ltName, null, noActions)),
                        lts, null, true),
                Arguments.of(List.of(new PlanRequestLabware(adhLt.getName(), null, noActions),
                        new PlanRequestLabware(ltName, null, noActions)), lts,
                        "Labware of type Visium ADH must have one tissue per row.",
                        false),

                Arguments.of(List.of(), null, "No labware are specified in the plan request.", null),
                Arguments.of(List.of(new PlanRequestLabware(preName, "SPECIAL1", noActions),
                        new PlanRequestLabware(preName, "SPECIAL1", noActions)),
                        lts, "Repeated barcode given for new labware: SPECIAL1", null),
                Arguments.of(new PlanRequestLabware(null, null, noActions),
                        lts, "Missing labware type.", null),
                Arguments.of(new PlanRequestLabware(preName, "EXTANT", noActions),
                        lts, "Labware with the barcode EXTANT already exists in the database.", null),
                Arguments.of(new PlanRequestLabware("Mist", null, noActions),
                        lts, "Unknown labware type: [Mist]", null),
                Arguments.of(List.of(
                        new PlanRequestLabware("Mist", null, noActions),
                        new PlanRequestLabware("MIST", null, noActions),
                        new PlanRequestLabware("Fog", null, noActions)
                ), lts, "Unknown labware types: [Mist, MIST, Fog]", null)
        );
    }

    static Stream<Arguments> hasDividedLayoutData() {
        // lwmap, prl, lt, expected

        Tissue[] tissues = IntStream.range(0,3)
                .mapToObj(i -> EntityFactory.makeTissue(EntityFactory.getDonor(), EntityFactory.getSpatialLocation()))
                .toArray(Tissue[]::new);
        Sample[] sams = IntStream.range(0,3)
                .mapToObj(i -> Sample.newBlock(10+i, tissues[i], EntityFactory.getBioState(), 0))
                .toArray(Sample[]::new);
        Labware[] blocks = Arrays.stream(sams)
                .map(EntityFactory::makeTube)
                .toArray(Labware[]::new);
        Labware someOtherBlock = EntityFactory.makeTube(sams[0]);

        UCMap<Labware> sourceLwMap = UCMap.from(Labware::getBarcode, blocks);

        Layout lt = new Layout(4,2);

        final Address A1 = new Address(1,1);
        final Address A2 = new Address(1,2);
        final Address B1 = new Address(2,1);
        final Address C1 = new Address(3,1);
        final Address D2 = new Address(4,2);
        final Address E1 = new Address(5,1); // address out of range
        final Stream<Arguments> argStream = Arrays.stream(new Object[][]{
                {A1, blocks[0], A1, blocks[0], A1, blocks[0], A2, blocks[0], B1, blocks[0], C1, blocks[1], C1, blocks[1], D2, blocks[1], true},
                {A2, blocks[0], C1, blocks[0], true},
                {A1, blocks[0], A1, blocks[0], A2, blocks[0], true},
                {C1, blocks[0], true},
                {A1, blocks[0], C1, blocks[1], E1, blocks[2], true}, // E1 entry is ignored
                {null, blocks[0], true}, // missing address is ignored
                {A1, null, true}, // missing source is ignored
                {A1, someOtherBlock, true}, // labware not found is ignored
                {true},
                {A1, blocks[0], A2, blocks[0], A2, blocks[1], C1, blocks[2], false},
                {A1, blocks[0], C1, blocks[1], D2, blocks[2], false},
        }).map(arr -> Arguments.of(sourceLwMap, toPRL(null, arr), lt, 2, arr[arr.length - 1]));

        final Stream<Arguments> otherArgStream = Stream.of(
                Arguments.of(sourceLwMap, new PlanRequestLabware(null, null,
                        List.of(
                                new PlanRequestAction(A1, sams[0].getId(), new PlanRequestSource(blocks[0].getBarcode(), A1), null),
                                new PlanRequestAction(A1, sams[1].getId(), new PlanRequestSource(blocks[0].getBarcode(), A2), null))),
                        lt, 2, true), // Invalid source address is ignored
                Arguments.of(sourceLwMap, new PlanRequestLabware(null, null,
                        List.of(new PlanRequestAction(A1, sams[0].getId(), new PlanRequestSource(blocks[0].getBarcode(), A1), null),
                                new PlanRequestAction(A2, sams[1].getId(), new PlanRequestSource(blocks[0].getBarcode(), A1), null))),
                        lt, 2, true) // Sample id not present in slot is ignored
        );

        return Stream.concat(argStream, otherArgStream);
    }

    static Stream<Arguments> checkLayoutData() {
        LabwareType unCustomLt = EntityFactory.getTubeType();
        LabwareType lt = EntityFactory.makeLabwareType(1,2, "Cassette");
        Layout ltLayout = lt.layout();
        return Arrays.stream(new Object[][] {
                {lt, null, null, ltLayout},
                {lt, 1, 2, ltLayout},
                {unCustomLt, 1, 1, unCustomLt.layout()},
                {unCustomLt, null, null, unCustomLt.layout()},
                {unCustomLt, 1, 2, "Labware type "+unCustomLt.getName()+" does not support custom size."},
                {lt, null, 3, new Layout(1,3)},
                {lt, 4, null, new Layout(4,2)},
                {lt, 0, 2, "Invalid number of rows requested in labware: 0"},
                {lt, 1, 0, "Invalid number of columns requested in labware: 0"},
                {lt, 1, 300, "Too many columns requested in labware: 300"},
                {lt, 300, 1, "Too many rows requested in labware: 300"},
        }).map(Arguments::of);
    }

    private static PlanRequestLabware toPRL(String ltName, Object[] data) {
        final Address A1 = new Address(1,1);

        List<PlanRequestAction> pras = IntStream.range(0, (data.length-1)/2)
                .mapToObj(i -> {
                    Address ad = (Address) data[2*i];
                    Labware lw = (Labware) data[2*i+1];
                    if (lw==null) {
                        return new PlanRequestAction(ad, 5, null, null);
                    }
                    return new PlanRequestAction(ad, lw.getFirstSlot().getSamples().get(0).getId(),
                            new PlanRequestSource(lw.getBarcode(), i%2==0 ? A1 : null), null);
                })
                .collect(toList());
        return new PlanRequestLabware(ltName, null, pras);
    }

    private static void assertProblems(Object expectedProblems, Collection<String> problems) {
        if (expectedProblems == null) {
            assertThat(problems).isEmpty();
        } else if (expectedProblems instanceof String) {
            assertThat(problems).containsOnly((String) expectedProblems);
        } else {
            //noinspection unchecked
            assertThat(problems).hasSameElementsAs((Iterable<String>) expectedProblems);
        }
    }

    private static <E> Stream<E> toStream(Object obj) {
        return EntityFactory.<E>nullableObjToList(obj).stream();
    }

    private static <E> Iterator<E> toIterator(Object obj) {
        return EntityFactory.<E>nullableObjToList(obj).iterator();
    }
}
