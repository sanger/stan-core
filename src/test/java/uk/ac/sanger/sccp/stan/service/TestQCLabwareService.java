package uk.ac.sanger.sccp.stan.service;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.*;
import uk.ac.sanger.sccp.stan.EntityFactory;
import uk.ac.sanger.sccp.stan.model.*;
import uk.ac.sanger.sccp.stan.repo.*;
import uk.ac.sanger.sccp.stan.request.OperationResult;
import uk.ac.sanger.sccp.stan.request.QCLabwareRequest;
import uk.ac.sanger.sccp.stan.request.QCLabwareRequest.QCLabware;
import uk.ac.sanger.sccp.stan.request.QCLabwareRequest.QCSampleComment;
import uk.ac.sanger.sccp.stan.service.validation.ValidationHelper;
import uk.ac.sanger.sccp.stan.service.validation.ValidationHelperFactory;
import uk.ac.sanger.sccp.stan.service.work.WorkService;
import uk.ac.sanger.sccp.utils.UCMap;
import uk.ac.sanger.sccp.utils.Zip;

import java.time.*;
import java.util.*;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static java.util.stream.Collectors.toList;
import static java.util.stream.Collectors.toSet;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static uk.ac.sanger.sccp.stan.Matchers.*;
import static uk.ac.sanger.sccp.stan.service.operation.AnalyserServiceImp.RUN_NAME;
import static uk.ac.sanger.sccp.utils.BasicUtils.inMap;
import static uk.ac.sanger.sccp.utils.BasicUtils.nullOrEmpty;

/**
 * Tests {@link QCLabwareServiceImp}
 */
public class TestQCLabwareService {
    @Mock
    private Clock mockClock;
    @Mock
    private ValidationHelperFactory mockValFactory;
    @Mock
    private OperationRepo mockOpRepo;
    @Mock
    private CommentRepo mockCommentRepo;
    @Mock
    private OperationCommentRepo mockOpComRepo;
    @Mock
    private OperationTypeRepo mockOpTypeRepo;
    @Mock
    private WorkService mockWorkService;
    @Mock
    private OperationService mockOpService;
    @Mock
    private LabwareNoteService mockLwNoteService;
    @Mock
    private ValidationHelper mockVal;
    private Set<String> problems;

    @InjectMocks
    private QCLabwareServiceImp service;

    private AutoCloseable mocking;

    @BeforeEach
    void setup() {
        mocking = MockitoAnnotations.openMocks(this);
        problems = new LinkedHashSet<>();
        when(mockValFactory.getHelper()).thenReturn(mockVal);
        when(mockVal.getProblems()).thenReturn(problems);
        service = spy(service);
    }

    @AfterEach
    void cleanup() throws Exception {
        mocking.close();
    }

    @ParameterizedTest
    @CsvSource({
            "other,false",
            "other,true",
            "atera,false",
            "xenium,true",
    })
    public void testPerform_ok(String tech, boolean terminated) {
        User user = EntityFactory.getUser();
        OperationType opType = EntityFactory.makeOperationType(switch (tech) {
            case "xenium" -> QCLabwareServiceImp.XENIUM_ANALYSER_QC_NAME;
            case "atera" -> QCLabwareServiceImp.ATERA_RUN_QC_NAME;
            default -> "opname";
        }, null);
        OperationType priorOpType = switch (tech) {
            case "xenium" ->  EntityFactory.makeOperationType("Xenium analyser", null);
            case "atera" ->  EntityFactory.makeOperationType("Atera run", null);
            default -> null;
        };
        Labware lw = EntityFactory.getTube();
        UCMap<Labware> lwMap = UCMap.from(Labware::getBarcode, lw);
        UCMap<Work> workMap = UCMap.from(Work::getWorkNumber, EntityFactory.makeWork("SGP1"));
        Map<Integer, Comment> commentMap = Map.of(5, new Comment(5, "A", "B"));
        QCLabware qcl = new QCLabware(lw.getBarcode(), null, null, null, null, null);
        QCLabwareRequest request = new QCLabwareRequest(opType.getName(), List.of(qcl), terminated);
        List<QCLabware> qcls = request.getLabware();
        Comment terminatedComment = new Comment(50, "terminated early", "misc");
        when(mockCommentRepo.findByCategoryAndText("misc", "terminated early")).thenReturn(Optional.of(terminatedComment));

        doReturn(priorOpType).when(service).priorOpType(any(), any());
        doReturn(opType).when(mockVal).checkOpType(anyString(), any(OperationTypeFlag.class));
        doReturn(lwMap).when(mockVal).checkLabware(anyCollection());
        doReturn(workMap).when(mockVal).checkWork(anyCollection());
        doNothing().when(service).checkTimestamps(any(), any(), any(), any());
        doReturn(commentMap).when(mockVal).checkCommentIds(any());
        doNothing().when(service).checkSampleComments(any(), any(), any());
        doNothing().when(service).checkRunNamesPresent(any(), any());
        doNothing().when(service).checkRunNames(any(), any(), any(), any());

        OperationResult opres = new OperationResult(List.of(new Operation()), List.of(lw));
        doReturn(opres).when(service).record(any(), any(), any(), any(), any(), any(), any());

        assertSame(opres, service.perform(user, request));
        verify(mockVal).checkOpType(request.getOperationType(), OperationTypeFlag.IN_PLACE);
        verify(mockVal).checkLabware(qcls.stream().map(QCLabware::getBarcode).collect(toList()));
        verify(mockVal).checkWork(qcls.stream().map(QCLabware::getWorkNumber).collect(toList()));
        verify(service).checkTimestamps(mockVal, qcls, lwMap, mockClock);
        verify(service).checkComments(mockVal, qcls);
        verify(service).checkSampleComments(mockVal, qcls, lwMap);
        verify(service).priorOpType(problems, opType);
        if (tech.equals("xenium")) {
            verify(service).checkRunNamesPresent(problems, qcls);
            verify(service).checkRunNames(problems, qcls, lwMap, priorOpType);
        } else if (tech.equals("atera")) {
            verify(service).checkRunNamesPresent(problems, qcls);
            verify(service).checkWholeRun(problems, qcls, lwMap, priorOpType);
        } else {
            verify(service, never()).checkRunNamesPresent(any(), any());
            verify(service).checkRunNames(problems, qcls, lwMap, priorOpType);
            verify(service, never()).checkWholeRun(any(), any(), any(), any());
        }

        verify(service).record(user, opType, qcls, lwMap, workMap, commentMap, terminated ? terminatedComment : null);
    }


    @Test
    public void testPerform_none() {
        User user = EntityFactory.getUser();
        OperationType opType = EntityFactory.makeOperationType("opname", null);
        QCLabwareRequest request = new QCLabwareRequest(opType.getName(), null, false);
        when(mockVal.checkOpType(any(), any(OperationTypeFlag.class))).thenReturn(opType);

        assertValidationException(() -> service.perform(user, request), List.of("No labware specified."));

        verify(mockVal).checkOpType(request.getOperationType(), OperationTypeFlag.IN_PLACE);
        verify(mockVal, never()).checkLabware(anyCollection());
        verify(mockVal, never()).checkWork(anyCollection());
        verify(service, never()).checkTimestamps(any(), any(), any(), any());
        verify(service, never()).checkComments(any(), any());
        verify(service, never()).checkSampleComments(any(), any(), any());
        verify(service, never()).checkRunNames(any(), any(), any(), any());
        verify(service, never()).record(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    public void testPerform_problems() {
        User user = EntityFactory.getUser();
        OperationType opType = EntityFactory.makeOperationType("opname", null);
        Labware lw = EntityFactory.getTube();
        UCMap<Labware> lwMap = UCMap.from(Labware::getBarcode, lw);
        UCMap<Work> workMap = UCMap.from(Work::getWorkNumber, EntityFactory.makeWork("SGP1"));
        Map<Integer, Comment> commentMap = Map.of(5, new Comment(5, "A", "B"));
        QCLabware qcl = new QCLabware(lw.getBarcode(), null, "SGP1", null, null, null);
        QCLabwareRequest request = new QCLabwareRequest(opType.getName(), List.of(qcl), true);
        when(mockCommentRepo.findByCategoryAndText("misc", "terminated early")).thenReturn(Optional.empty());
        List<QCLabware> qcls = request.getLabware();
        problems.add("Problem A.");
        problems.add("Problem B.");

        when(mockVal.checkOpType(any(), any(OperationTypeFlag.class))).thenReturn(opType);
        when(mockVal.checkLabware(anyCollection())).thenReturn(lwMap);
        when(mockVal.checkWork(anyCollection())).thenReturn(workMap);
        doReturn(null).when(service).priorOpType(any(), any());

        doAnswer(addProblem("Bad time")).when(service).checkTimestamps(any(), any(), any(), any());
        doAnswer(addProblem("Bad comment", commentMap)).when(service).checkComments(any(), any());
        doAnswer(addProblem("Bad run name")).when(service).checkRunNames(any(), any(), any(), any());

        assertValidationException(() -> service.perform(user, request),
                List.of("Problem A.", "Problem B.", "Bad time", "Bad comment", "Bad run name",
                "Terminated early comment missing from database."));

        verify(mockVal).checkOpType(request.getOperationType(), OperationTypeFlag.IN_PLACE);
        verify(mockVal).checkLabware(List.of(lw.getBarcode()));
        verify(mockVal).checkWork(List.of("SGP1"));
        verify(service).checkTimestamps(any(), same(qcls), same(lwMap), same(mockClock));
        verify(service).checkComments(any(), same(qcls));
        verify(service).checkRunNames(any(), same(qcls), same(lwMap), isNull());

        verify(service, never()).record(any(), any(), any(), any(), any(), any(), any());
    }

    @ParameterizedTest
    @CsvSource({
            "Xenium analyser QC, Xenium analyser,",
            "Atera run QC, Atera run,",
            "Bananas,,",
            "Atera run QC,,Prior operation type Atera run missing from database.",
    })
    void testPriorOpType(String qcOpName, String priorOpName, String expectedProblem) {
        OperationType qcOpType = qcOpName==null ? null : EntityFactory.makeOperationType(qcOpName, null);
        OperationType priorOpType = priorOpName==null ? null : EntityFactory.makeOperationType(priorOpName, null);
        when(mockOpTypeRepo.findByName(priorOpName)).thenReturn(Optional.ofNullable(priorOpType));

        List<String> problems = new ArrayList<>();
        assertSame(priorOpType, service.priorOpType(problems, qcOpType));
        assertProblem(problems, expectedProblem);
    }

    @Test
    public void testCheckTimestamps() {
        ZoneId zone = ZoneId.systemDefault();
        Clock clock = Clock.fixed(ldt(2).toInstant(ZoneOffset.UTC), zone);
        final LabwareType lt = EntityFactory.getTubeType();
        Labware[] lws = IntStream.rangeClosed(1,3)
                .mapToObj(i -> EntityFactory.makeEmptyLabware(lt, "STAN-"+i))
                .toArray(Labware[]::new);
        LocalDateTime[] times = IntStream.rangeClosed(1, lws.length)
                .mapToObj(TestQCLabwareService::ldt)
                .toArray(LocalDateTime[]::new);
        times[times.length-1] = null;

        List<QCLabware> qcls = IntStream.range(0, lws.length)
                .mapToObj(i -> new QCLabware(lws[i].getBarcode(), null, null, times[i], null, null))
                .collect(toList());

        doNothing().when(mockVal).checkTimestamp(any(), any(), any());
        UCMap<Labware> lwMap = UCMap.from(Labware::getBarcode, lws);

        service.checkTimestamps(mockVal, qcls, lwMap, clock);

        LocalDate today = LocalDate.of(2023,1,2);
        for (int i = 0; i < lws.length; ++i) {
            verify(mockVal).checkTimestamp(times[i], today, lws[i]);
        }
    }

    @ParameterizedTest
    @CsvSource({"false,false,false", "true,false,false", "false,true,false", "false,false,true"})
    public void testCheckComments(boolean anyRepeat,  boolean scRepeat, boolean anyProblem) {
        String expectedProblem = (anyProblem ? "Bad comment" :
                (anyRepeat || scRepeat) ? "Duplicate comments specified for barcode STAN-1."
                        : null);
        List<Integer> commentIds = anyRepeat ? List.of(1,2,3,2) : List.of(1,2,3);
        final Address A1 = new Address(1,1), A2 = new Address(1,2);
        List<QCSampleComment> scs = List.of(
                new QCSampleComment(A1, 4, 5),
                new QCSampleComment(A2, 4, 5),
                new QCSampleComment(A1,5,5),
                new QCSampleComment(A1,4, scRepeat ? 5 : 6)
        );
        List<Integer> combinedCommentIds = Stream.concat(commentIds.stream(),
                scs.stream().map(QCSampleComment::getCommentId)).toList();
        QCLabware qcl = new QCLabware("STAN-1", null, null, null, commentIds, scs);
        var qcls = List.of(qcl);
        Map<Integer, Comment> commentMap = Map.of(
                1, new Comment(1, "A", "B"),
                2, new Comment(2, "C", "D")
        );
        when(mockVal.checkCommentIds(any())).thenReturn(commentMap);
        if (anyProblem) {
            problems.add(expectedProblem);
        }
        assertSame(commentMap, service.checkComments(mockVal, qcls));
        assertProblem(problems, expectedProblem);
        ArgumentCaptor<Stream<Integer>> idStreamCaptor = streamCaptor();
        verify(mockVal).checkCommentIds(idStreamCaptor.capture());
        assertThat(idStreamCaptor.getValue()).containsExactlyElementsOf(combinedCommentIds);
    }

    @Test
    public void testCheckSampleComments_valid() {
        LabwareType lt = EntityFactory.makeLabwareType(1,2);
        Sample[] samples = EntityFactory.makeSamples(2);

        Labware[] lws = new Labware[2];
        lws[0] = EntityFactory.makeLabware(lt, samples);
        lws[1] = EntityFactory.makeEmptyLabware(lt);
        lws[1].getFirstSlot().addSample(samples[0]);
        lws[1].getFirstSlot().addSample(samples[1]);
        lws[0].setBarcode("STAN-10");
        lws[1].setBarcode("STAN-11");
        UCMap<Labware> lwMap = UCMap.from(Labware::getBarcode, lws);
        final Address A1 = new Address(1,1), A2 = new Address(1,2);
        List<QCSampleComment> scs1 = List.of(
                new QCSampleComment(A1, samples[0].getId(), 3),
                new QCSampleComment(A2, samples[1].getId(), 4)
        );
        List<QCSampleComment> scs2 = List.of(
                new QCSampleComment(A1, samples[0].getId(), 5),
                new QCSampleComment(A1, samples[1].getId(), 6)
        );

        List<QCLabware> qcls = List.of(
                new QCLabware("STAN-10", null, null, null, null, scs1),
                new QCLabware("STAN-11", null, null, null, null, scs2),
                new QCLabware("STAN-12", null, null, null, null, List.of())
        );

        service.checkSampleComments(mockVal, qcls, lwMap);
        assertThat(problems).isEmpty();
    }

    @Test
    public void testCheckSampleComments_invalid() {
        LabwareType lt = EntityFactory.makeLabwareType(1,2);
        Sample[] samples = EntityFactory.makeSamples(2);
        Labware lw = EntityFactory.makeLabware(lt, samples);
        lw.setBarcode("STAN-10");
        final Address A1 = new Address(1,1), A2 = new Address(1,2), A3 = new Address(1,3);
        List<QCSampleComment> scs = List.of(
                new QCSampleComment(null, 17, 18),
                new QCSampleComment(A3, 18, 19),
                new QCSampleComment(A2, 1, 20),
                new QCSampleComment(A1, null, 21)
        );
        QCLabware qcl = new QCLabware(lw.getBarcode(), null, null, null, null, scs);

        service.checkSampleComments(mockVal, List.of(qcl), UCMap.from(Labware::getBarcode, lw));

        assertThat(problems).containsExactlyInAnyOrder("Missing slot address for sample comment.",
                "No slot at address A3 in labware STAN-10.",
                "Missing sample ID for sample comment.",
                "Sample ID 1 is not present in slot A2 of labware STAN-10."
        );
    }

    @ParameterizedTest
    @ValueSource(booleans={true, false})
    public void testCheckRunNamesPresent(boolean ok) {
        List<QCLabware> qcls = List.of(
                new QCLabware("STAN-A1", "run1", null, null, null, null),
                new QCLabware("STAN-A2", "run2", null, null, null, null)
        );
        if (!ok) {
            qcls.getLast().setRunName("");
        }
        List<String> problems = new ArrayList<>(ok ? 0 : 1);
        service.checkRunNamesPresent(problems, qcls);
        assertProblem(problems, ok ? null : "Missing run name.");
    }

    @Test
    public void testCheckRunNames_none() {
        Labware lw = EntityFactory.getTube();
        List<QCLabware> qcls = List.of(
                new QCLabware(lw.getBarcode(), null, "SGP1", null, null, null)
        );
        UCMap<Labware> lwMap = UCMap.from(Labware::getBarcode, lw);
        List<String> problems = new ArrayList<>(0);
        OperationType priorOpType = EntityFactory.makeOperationType("prior", null);
        service.checkRunNames(problems, qcls, lwMap, priorOpType);
        verifyNoInteractions(mockLwNoteService);
        assertThat(problems).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
            "true,true",
            "false,true",
            "true,false",
    })
    public void testCheckRunNames(boolean hasPriorOp, boolean valid) {
        LabwareType lt = EntityFactory.getTubeType();
        Labware[] lws = IntStream.range(0,3).mapToObj(i -> EntityFactory.makeEmptyLabware(lt, "STAN-"+i)).toArray(Labware[]::new);
        OperationType priorOpType = hasPriorOp ? EntityFactory.makeOperationType("prior", null) : null;
        UCMap<Labware> lwMap = UCMap.from(Labware::getBarcode, lws);
        List<QCLabware> qcls = List.of(
                new QCLabware(lws[0].getBarcode(), "run1", null, null, null, null),
                new QCLabware(lws[1].getBarcode(), "run2", null, null, null, null),
                new QCLabware(lws[2].getBarcode(), null, null, null, null, null)
        );
        List<LabwareNote> notes = List.of(
                new LabwareNote(1, lws[0].getId(), 100, "run", "run1"),
                new LabwareNote(1, lws[0].getId(), 101, "run", "runA"),
                new LabwareNote(1, lws[1].getId(), 102, "run", "run2"),
                new LabwareNote(1, lws[1].getId(), 103, "run", "runB")
        );
        if (hasPriorOp) {
            when(mockLwNoteService.findNamedNotesForLabwaresAndOperationType(any(), any(), any())).thenReturn(notes);
        } else {
            when(mockLwNoteService.findNamedNotesForLabwares(any(), any())).thenReturn(notes);
        }

        Set<Labware> lwSet;
        if (valid) {
            lwSet = Set.of(lws[0], lws[1]);
        } else {
            lwSet = Set.of(lws[0], lws[1], lws[2]);
            qcls.get(1).setRunName("runX");
            qcls.get(2).setRunName("runY");
        }

        List<String> problems = new ArrayList<>(valid ? 0 : 2);
        service.checkRunNames(problems, qcls, lwMap, priorOpType);
        if (hasPriorOp) {
            verify(mockLwNoteService).findNamedNotesForLabwaresAndOperationType(RUN_NAME, lwSet, priorOpType);
        } else {
            verify(mockLwNoteService).findNamedNotesForLabwares(RUN_NAME, lwSet);
        }
        if (valid) {
            assertThat(problems).isEmpty();
        } else {
            assertThat(problems).containsExactlyInAnyOrder(
                    "runX is not a recorded run-name for labware STAN-1.",
                    "runY is not a recorded run-name for labware STAN-2."
            );
        }
    }

    @ParameterizedTest
    @CsvSource(value={
            "run1 run1; stan-1 stan-2; STAN-1 STAN-2;",
            "run1 run2; STAN-1 STAN-2; STAN-1 STAN-2;More than one run name specified in request.",
            "run1 run1 run1; stan-1 stan-2 stan-3; STAN-1 STAN-2;Labware not part of specified run: [STAN-3]",
            "run1 run1; stan-1 STAN-2; STAN-1 STAN-2 STAN-3 STAN-4;2 labware that were part of run run1 are missing from this request.",
            "run1 run1; stan-1 STAN-2; STAN-1 STAN-3;Labware not part of specified run: [STAN-2]/1 labware that was part of run run1 is missing from this request.",
    }, delimiter=';')
    public void testCheckWholeRun(String runsJoined, String requestBarcodesJoined, String runBarcodesJoined,
                                  String problemsJoined) {
        OperationType priorOpType = EntityFactory.makeOperationType("atera run", null);
        String[] runs = runsJoined.split("\\s+");
        String[] requestBarcodes = requestBarcodesJoined.split("\\s+");
        String[] runBarcodes = runBarcodesJoined.split("\\s+");
        String[] expectedProblems = problemsJoined==null ? new String[0] : problemsJoined.split("/");
        final LabwareType lt = EntityFactory.getTubeType();
        List<Labware> labware = Stream.concat(Arrays.stream(requestBarcodes), Arrays.stream(runBarcodes))
                .filter(bc -> !nullOrEmpty(bc))
                .map(String::toUpperCase)
                .distinct()
                .map(bc -> EntityFactory.makeEmptyLabware(lt, bc))
                .toList();
        UCMap<Labware> allLwMap = UCMap.from(labware, Labware::getBarcode);
        List<QCLabware> qcls = Zip.of(Arrays.stream(runs), Arrays.stream(requestBarcodes))
                .map((run, bc) -> new QCLabware(bc, run, null, null, null, null))
                .toList();
        Set<Integer> runLwIds = Arrays.stream(runBarcodes)
                .filter(bc -> !nullOrEmpty(bc))
                .map(bc -> allLwMap.get(bc).getId())
                .collect(toSet());
        when(mockLwNoteService.findLabwareIdsWithSpecificNote(any(), any(), any())).thenReturn(runLwIds);
        List<String> problems = new ArrayList<>(expectedProblems.length);
        UCMap<Labware> requestLwMap = Arrays.stream(requestBarcodes)
                .map(allLwMap::get)
                .collect(UCMap.toUCMap(Labware::getBarcode));
        service.checkWholeRun(problems, qcls, requestLwMap, priorOpType);
        if (runs.length==1) {
            verify(mockLwNoteService).findLabwareIdsWithSpecificNote("run", runs[0], priorOpType);
        }
        assertThat(problems).containsExactlyInAnyOrder(expectedProblems);
    }

    private static LocalDateTime ldt(int day) {
        return LocalDateTime.of(2023,1,day,12,0);
    }

    @Test
    public void testRecord() {
        User user = EntityFactory.getUser();
        OperationType opType = EntityFactory.makeOperationType("foo", null);
        LabwareType lt = EntityFactory.getTubeType();
        Labware[] lws = IntStream.rangeClosed(1,3)
                .mapToObj(i -> EntityFactory.makeEmptyLabware(lt, "STAN-"+i))
                .toArray(Labware[]::new);
        UCMap<Labware> lwMap = UCMap.from(Labware::getBarcode, lws);
        Work work = EntityFactory.makeWork("SGP1");
        UCMap<Work> workMap = UCMap.from(Work::getWorkNumber, work);
        Comment terminatedComment = new Comment(4, "terminated early", "misc");
        Map<Integer, Comment> commentMap = Map.of(5, new Comment(5, "A", "B"));

        List<QCLabware> qcls = List.of(new QCLabware("STAN-1", null, "SGP1", ldt(1), List.of(1,2), null),
                new QCLabware("STAN-2", null, "SGP1", ldt(2), null, null),
                new QCLabware("STAN-3", null, null, null, List.of(3), null));
        Operation[] ops = IntStream.rangeClosed(1, lws.length)
                .mapToObj(i -> new Operation(i, opType, null, null, null))
                .toArray(Operation[]::new);
        for (int i = 0; i < lws.length; ++i) {
            when(mockOpService.createOperationInPlace(opType, user, lws[i], null, null)).thenReturn(ops[i]);
        }
        doNothing().when(service).linkWorks(any(), any(), any());
        doNothing().when(service).linkComments(any(), any(), any(), any(), any());
        OperationResult opRes = new OperationResult(Arrays.asList(ops), Arrays.asList(lws));
        doNothing().when(service).saveNotes(any(), any(), any());
        doReturn(opRes).when(service).assembleResult(any(), any(), any());

        assertSame(opRes, service.record(user, opType, qcls, lwMap, workMap, commentMap, terminatedComment));
        UCMap<Operation> lwOps = new UCMap<>(lws.length);
        for (int i = 0; i < lws.length; ++i) {
            lwOps.put(lws[i].getBarcode(), ops[i]);
        }

        for (Labware lw : lws) {
            verify(mockOpService).createOperationInPlace(opType, user, lw, null, null);
        }
        for (int i = 0; i < 2; ++i) {
            assertEquals(qcls.get(i).getCompletion(), ops[i].getPerformed());
        }
        verify(mockOpRepo).saveAll(List.of(ops[0], ops[1]));
        verify(service).linkWorks(qcls, workMap, lwOps);
        verify(service).linkComments(qcls, commentMap, lwOps, lwMap, terminatedComment);
        verify(service).saveNotes(qcls, lwOps, lwMap);
        verify(service).assembleResult(qcls, lwOps, lwMap);
    }

    @Test
    public void testLinkWorks() {
        Work[] works = IntStream.rangeClosed(1,2)
                .mapToObj(i -> new Work(i, "SGP"+i, null, null, null, null, null, null))
                .toArray(Work[]::new);
        Operation[] ops = IntStream.rangeClosed(1,3)
                .mapToObj(i -> new Operation(i, null, null, null, null))
                .toArray(Operation[]::new);
        UCMap<Work> workMap = UCMap.from(Work::getWorkNumber, works);
        UCMap<Operation> lwOps = new UCMap<>(3);
        for (int i = 0; i < ops.length; ++i) {
            lwOps.put("STAN-"+(i+1), ops[i]);
        }
        List<QCLabware> qcls = List.of(
                new QCLabware("STAN-1", null, "SGP1", null, null, null),
                new QCLabware("STAN-2", null, "SGP2", null, null, null),
                new QCLabware("STAN-3", null, "SGP1", null, null, null)
        );
        service.linkWorks(qcls, workMap, lwOps);

        verify(mockWorkService).link(works[0], List.of(ops[0], ops[2]));
        verify(mockWorkService).link(works[1], List.of(ops[1]));
        verifyNoMoreInteractions(mockWorkService);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void testLinkComments(boolean terminated) {
        Comment terminatedComment = terminated ? new Comment(50, "terminated early", "misc") : null;
        Comment[] comments = IntStream.rangeClosed(1,3)
                .mapToObj(i -> new Comment(i, "com"+i, "cat"))
                .toArray(Comment[]::new);
        Map<Integer, Comment> commentMap = Arrays.stream(comments).collect(inMap(Comment::getId));
        Operation[] ops = IntStream.rangeClosed(11,13)
                .mapToObj(i -> {
                    Operation op = new Operation();
                    op.setId(i);
                    return op;
                })
                .toArray(Operation[]::new);
        LabwareType lt = EntityFactory.makeLabwareType(1,2);
        Labware[] lws = IntStream.rangeClosed(21,23)
                .mapToObj(i -> {
                    Labware lw = EntityFactory.makeEmptyLabware(lt, "STAN-"+i);
                    lw.setId(i);
                    return lw;
                })
                .toArray(Labware[]::new);
        UCMap<Operation> lwOps = new UCMap<>(lws.length);
        IntStream.range(0, lws.length)
                .forEach(i -> lwOps.put(lws[i].getBarcode(), ops[i]));
        UCMap<Labware> lwMap = UCMap.from(Labware::getBarcode, lws);
        final Address A1 = new Address(1,1), A2 = new Address(1,2);

        List<QCLabware> qcls = List.of(
                new QCLabware("STAN-21", null, null, null, List.of(1,2,3), null),
                new QCLabware("STAN-22", null, null, null, null, List.of(new QCSampleComment(A1, 10,1))),
                new QCLabware("STAN-23", null, null, null, List.of(2), List.of(new QCSampleComment(A2, 11, 2)))
        );

        service.linkComments(qcls, commentMap, lwOps, lwMap, terminatedComment);
        //noinspection unchecked
        ArgumentCaptor<Collection<OperationComment>> captor = ArgumentCaptor.forClass(Collection.class);

        verify(mockOpComRepo).saveAll(captor.capture());
        Collection<OperationComment> opComs = captor.getValue();
        List<OperationComment> expectedOpComs = List.of(
                new OperationComment(null, comments[0], ops[0].getId(), null, null, lws[0].getId()),
                new OperationComment(null, comments[1], ops[0].getId(), null, null, lws[0].getId()),
                new OperationComment(null, comments[2], ops[0].getId(), null, null, lws[0].getId()),
                new OperationComment(null, comments[1], ops[2].getId(), null, null, lws[2].getId()),
                new OperationComment(null, comments[0], ops[1].getId(), 10, lws[1].getSlot(A1).getId(), null),
                new OperationComment(null, comments[1], ops[2].getId(), 11, lws[2].getSlot(A2).getId(), null)
        );
        if (terminated) {
            List<OperationComment> newOpComs = new ArrayList<>(expectedOpComs.size()+ops.length);
            newOpComs.addAll(expectedOpComs);
            Zip.of(Arrays.stream(ops), Arrays.stream(lws))
                            .forEach((op, lw) -> newOpComs.add(new OperationComment(null, terminatedComment, op.getId(), null, null, lw.getId())));
            expectedOpComs = newOpComs;
        }
        assertThat(opComs).containsExactlyInAnyOrderElementsOf(expectedOpComs);
    }

    @Test
    public void testSaveNotes_none() {
        LabwareType lt = EntityFactory.getTubeType();
        Labware[] lws = IntStream.range(0,2).mapToObj(i -> EntityFactory.makeEmptyLabware(lt, "STAN-"+i)).toArray(Labware[]::new);
        UCMap<Labware> lwMap = UCMap.from(Labware::getBarcode, lws);
        List<QCLabware> qcls = List.of(
                new QCLabware("STAN-0", null, null, null, null, null),
                new QCLabware("STAN-1", "", null, null, null, null)
        );
        UCMap<Operation> opsMap = new UCMap<>();
        service.saveNotes(qcls, opsMap, lwMap);
        verifyNoInteractions(mockLwNoteService);
    }

    @Test
    public void testSaveNotes() {
        LabwareType lt = EntityFactory.getTubeType();
        Labware[] lws = IntStream.range(0,3).mapToObj(i -> EntityFactory.makeEmptyLabware(lt, "STAN-"+i)).toArray(Labware[]::new);
        UCMap<Labware> lwMap = UCMap.from(Labware::getBarcode, lws);
        List<QCLabware> qcls = List.of(
                new QCLabware("STAN-0", "run0", null, null, null, null),
                new QCLabware("STAN-1", "run1", null, null, null, null),
                new QCLabware("STAN-2", null, null, null, null, null)
        );
        UCMap<Operation> ops = new UCMap<>(1);
        ops.put("STAN-0", new Operation());
        service.saveNotes(qcls, ops, lwMap);
        UCMap<String> noteValues = new UCMap<>(2);
        noteValues.put("STAN-0", "run0");
        noteValues.put("STAN-1", "run1");

        verify(mockLwNoteService).createNotes(RUN_NAME, lwMap, ops, noteValues);
    }

    @Test
    public void testAssembleResult() {
        Labware[] lws = IntStream.rangeClosed(1,3)
                .mapToObj(i -> new Labware(i, "STAN-"+i, null, null))
                .toArray(Labware[]::new);
        UCMap<Labware> lwMap = UCMap.from(Labware::getBarcode, lws);
        UCMap<Operation> lwOps = new UCMap<>(lws.length);
        Operation[] ops = IntStream.range(0, lws.length)
                .mapToObj(i -> {
                    Operation op = new Operation();
                    op.setId(100+i);
                    lwOps.put(lws[i].getBarcode(), op);
                    return op;
                })
                .toArray(Operation[]::new);
        List<QCLabware> qcls = Arrays.stream(lws)
                .map(lw -> new QCLabware(lw.getBarcode(), null, null, null, null, null))
                .collect(toList());

        OperationResult opres = service.assembleResult(qcls, lwOps, lwMap);
        assertThat(opres.getOperations()).containsExactly(ops);
        assertThat(opres.getLabware()).containsExactly(lws);
    }
}