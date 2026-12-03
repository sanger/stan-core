package uk.ac.sanger.sccp.stan.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import uk.ac.sanger.sccp.stan.model.*;
import uk.ac.sanger.sccp.stan.repo.*;
import uk.ac.sanger.sccp.stan.request.OperationResult;
import uk.ac.sanger.sccp.stan.request.QCLabwareRequest;
import uk.ac.sanger.sccp.stan.request.QCLabwareRequest.QCLabware;
import uk.ac.sanger.sccp.stan.request.QCLabwareRequest.QCSampleComment;
import uk.ac.sanger.sccp.stan.service.operation.AnalyserServiceImp;
import uk.ac.sanger.sccp.stan.service.validation.ValidationHelper;
import uk.ac.sanger.sccp.stan.service.validation.ValidationHelperFactory;
import uk.ac.sanger.sccp.stan.service.work.WorkService;
import uk.ac.sanger.sccp.utils.UCMap;

import java.time.Clock;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Stream;

import static java.util.stream.Collectors.toList;
import static java.util.stream.Collectors.toSet;
import static uk.ac.sanger.sccp.stan.service.operation.AnalyserServiceImp.RUN_NAME;
import static uk.ac.sanger.sccp.utils.BasicUtils.*;

/**
 * @author dr6
 */
@Service
public class QCLabwareServiceImp implements QCLabwareService {
    public static final String XENIUM_ANALYSER_QC_NAME = "Xenium analyser QC", ATERA_RUN_QC_NAME = "Atera run QC";
    private final Clock clock;
    private final ValidationHelperFactory valFactory;
    private final OperationRepo opRepo;
    private final CommentRepo commentRepo;
    private final OperationCommentRepo opComRepo;
    private final OperationTypeRepo opTypeRepo;
    private final WorkService workService;
    private final OperationService opService;
    private final LabwareNoteService lwNoteService;

    @Autowired
    public QCLabwareServiceImp(Clock clock, ValidationHelperFactory valFactory,
                               OperationRepo opRepo, CommentRepo commentRepo, OperationCommentRepo opComRepo,
                               OperationTypeRepo opTypeRepo,
                               WorkService workService, OperationService opService,
                               LabwareNoteService lwNoteService) {
        this.clock = clock;
        this.valFactory = valFactory;
        this.opRepo = opRepo;
        this.commentRepo = commentRepo;
        this.opComRepo = opComRepo;
        this.opTypeRepo = opTypeRepo;
        this.workService = workService;
        this.opService = opService;
        this.lwNoteService = lwNoteService;
    }

    @Override
    public OperationResult perform(User user, QCLabwareRequest request) throws ValidationException {
        ValidationHelper val = valFactory.getHelper();
        OperationType opType = val.checkOpType(request.getOperationType(), OperationTypeFlag.IN_PLACE);
        List<QCLabware> qcls = request.getLabware();
        if (nullOrEmpty(qcls)) {
            Set<String> problems = val.getProblems();
            problems.add("No labware specified.");
            throw new ValidationException(problems);
        }
        UCMap<Labware> lwMap = val.checkLabware(qcls.stream().map(QCLabware::getBarcode).collect(toList()));
        UCMap<Work> workMap = val.checkWork(qcls.stream().map(QCLabware::getWorkNumber).collect(toList()));
        checkTimestamps(val, qcls, lwMap, clock);
        Comment terminatedComment = null;
        if (request.isTerminated()) {
            Optional<Comment> opt = commentRepo.findByCategoryAndText("misc", "terminated early");
            if (opt.isPresent()) {
                terminatedComment = opt.get();
            } else {
                val.getProblems().add("Terminated early comment missing from database.");
            }
        }
        Map<Integer, Comment> commentMap = checkComments(val, qcls);
        checkSampleComments(val, qcls, lwMap);
        OperationType priorOpType = priorOpType(val.getProblems(), opType);
        if (priorOpType != null) {
            checkRunNamesPresent(val.getProblems(), qcls);
        }
        if (priorOpType != null && opType.getName().equalsIgnoreCase(ATERA_RUN_QC_NAME)) {
            // Atera checks in a particular way to make sure the request labware matches the run
            checkWholeRun(val.getProblems(), qcls, lwMap, priorOpType);
        } else {
            checkRunNames(val.getProblems(), qcls, lwMap, priorOpType);
        }
        if (!val.getProblems().isEmpty()) {
            throw new ValidationException(val.getProblems());
        }

        return record(user, opType, qcls, lwMap, workMap, commentMap, terminatedComment);
    }

    public OperationType priorOpType(Collection<String> problems, OperationType qcOpType) {
        if (qcOpType != null) {
            String name = null;
            if (qcOpType.getName().equalsIgnoreCase(ATERA_RUN_QC_NAME)) {
                name = AnalyserServiceImp.Tech.atera.getOpName();
            } else if (qcOpType.getName().equalsIgnoreCase(XENIUM_ANALYSER_QC_NAME)) {
                name = AnalyserServiceImp.Tech.xenium.getOpName();
            }
            if (name != null) {
                var priorOpTypeOpt = opTypeRepo.findByName(name);
                if (priorOpTypeOpt.isPresent()) {
                    return priorOpTypeOpt.get();
                }
                problems.add("Prior operation type "+name+" missing from database.");
            }
        }
        return null;
    }

    /**
     * Checks the timestamps in the request
     * @param val validation helper
     * @param qcls request
     * @param lwMap specified labware mapped from barcode
     * @param clock clock to get current time
     */
    public void checkTimestamps(ValidationHelper val, List<QCLabware> qcls, UCMap<Labware> lwMap, Clock clock) {
        LocalDate today = LocalDate.now(clock);
        qcls.forEach(qcl -> val.checkTimestamp(qcl.getCompletion(), today, lwMap.get(qcl.getBarcode())));
    }

    /**
     * Loads and the comments specified in the request
     * @param val validation helper
     * @param qcls request
     * @return comments mapped from their ids
     */
    public Map<Integer, Comment> checkComments(ValidationHelper val, List<QCLabware> qcls) {
        Stream<Integer> commentIds = Stream.concat(
                qcls.stream().flatMap(qcl -> qcl.getComments().stream()),
                qcls.stream().map(QCLabware::getSampleComments)
                        .filter(Objects::nonNull)
                        .flatMap(scs -> scs.stream().map(QCSampleComment::getCommentId))
        );
        Map<Integer, Comment> commentMap = val.checkCommentIds(commentIds);
        for (QCLabware qcl : qcls) {
            if (nullOrEmpty(qcl.getBarcode())) {
                continue;
            }
            if (containsDupes(qcl.getComments()) || !nullOrEmpty(qcl.getSampleComments()) && containsDupes(qcl.getSampleComments())) {
                val.getProblems().add("Duplicate comments specified for barcode "+qcl.getBarcode()+".");
            }
        }
        return commentMap;
    }

    /**
     * Checks the validity of sample comments specified in the request
     * @param val validation helper
     * @param qcls labware in the request
     * @param labware map to look up labware
     */
    public void checkSampleComments(ValidationHelper val, List<QCLabware> qcls, UCMap<Labware> labware) {
        for (QCLabware qcl : qcls) {
            if (nullOrEmpty(qcl.getSampleComments())) {
                continue;
            }
            Labware lw = labware.get(qcl.getBarcode());
            for (QCSampleComment sc : qcl.getSampleComments()) {
                Slot slot = null;
                if (sc.getAddress()==null) {
                    val.getProblems().add("Missing slot address for sample comment.");
                } else if (lw!=null) {
                    slot = lw.optSlot(sc.getAddress()).orElse(null);
                    if (slot==null) {
                        val.getProblems().add(String.format("No slot at address %s in labware %s.",
                                sc.getAddress(), lw.getBarcode()));
                    }
                }
                if (sc.getSampleId()==null) {
                    val.getProblems().add("Missing sample ID for sample comment.");
                } else if (slot!=null && slot.getSamples().stream().noneMatch(sam -> sam.getId().equals(sc.getSampleId()))) {
                    val.getProblems().add(String.format("Sample ID %s is not present in slot %s of labware %s.",
                            sc.getSampleId(), sc.getAddress(), lw.getBarcode()));
                }
            }
        }
    }

    /**
     * Check that each qcl has a run-name
     * @param problems receptacle for problems found
     * @param qcls the details of the labware qc
     */
    public void checkRunNamesPresent(Collection<String> problems, Collection<QCLabware> qcls) {
        if (qcls.stream().anyMatch(qcl -> nullOrEmpty(qcl.getRunName()))) {
            problems.add("Missing run name.");
        }
    }

    /**
     * Checks that run-names (if supplied) are valid for the indicated labware
     * @param problems receptacle for problems
     * @param qcls request
     * @param lwMap map of labware from barcode
     * @param priorOpType the prior operation type that recorded the run
     */
    public void checkRunNames(Collection<String> problems, List<QCLabware> qcls, UCMap<Labware> lwMap,
                              OperationType priorOpType) {
        Set<Labware> notedLabware = qcls.stream()
                .filter(qcl -> !nullOrEmpty(qcl.getRunName()))
                .map(qcl -> lwMap.get(qcl.getBarcode()))
                .filter(Objects::nonNull)
                .collect(toSet());
        if (notedLabware.isEmpty()) {
            return;
        }
        Map<Integer, Set<String>> lwIdNoteValues = new HashMap<>();
        final List<LabwareNote> runNotes;
        if (priorOpType==null) {
            runNotes = lwNoteService.findNamedNotesForLabwares(RUN_NAME, notedLabware);
        } else {
            runNotes = lwNoteService.findNamedNotesForLabwaresAndOperationType(RUN_NAME, notedLabware, priorOpType);
        }
        for (LabwareNote note : runNotes) {
            lwIdNoteValues.computeIfAbsent(note.getLabwareId(), k -> new HashSet<>()).add(note.getValue().toUpperCase());
        }
        for (QCLabware qcl : qcls) {
            if (!nullOrEmpty(qcl.getRunName())) {
                Labware lw = lwMap.get(qcl.getBarcode());
                if (lw != null) {
                    Set<String> values = lwIdNoteValues.get(lw.getId());
                    if (values == null || !values.contains(qcl.getRunName().toUpperCase())) {
                        problems.add(String.format("%s is not a recorded run-name for labware %s.", qcl.getRunName(), lw.getBarcode()));
                    }
                }
            }
        }
    }

    /**
     * Checks that one consistent run name is given and that labware in the request match the labware in the run
     * @param problems receptacle for problems
     * @param qcls request
     * @param lwMap map of labware from barcode
     * @param priorOpType the prior operation type that recorded the run
     */
    public void checkWholeRun(Collection<String> problems, List<QCLabware> qcls, UCMap<Labware> lwMap,
                              OperationType priorOpType) {
        Set<String> runs = qcls.stream()
                .map(QCLabware::getRunName)
                .filter(run -> !nullOrEmpty(run))
                .collect(toSet());
        if (runs.size() > 1) {
            problems.add("More than one run name specified in request.");
        }
        if (runs.size() != 1) {
            return;
        }
        String run = runs.iterator().next();
        Set<Labware> labware = qcls.stream()
                .filter(qcl -> !nullOrEmpty(qcl.getRunName()))
                .map(qcl -> lwMap.get(qcl.getBarcode()))
                .filter(Objects::nonNull)
                .collect(toSet());
        Set<Integer> notedLwIds = lwNoteService.findLabwareIdsWithSpecificNote(RUN_NAME, run, priorOpType);
        List<String> barcodesNotPartOfRun = labware.stream()
                .filter(lw -> !notedLwIds.contains(lw.getId()))
                .map(Labware::getBarcode)
                .toList();
        if (!barcodesNotPartOfRun.isEmpty()) {
            problems.add("Labware not part of specified run: " + barcodesNotPartOfRun);
        }
        Set<Integer> requestLwIds = lwMap.values().stream().map(Labware::getId).collect(toSet());
        int numMissingFromRequest = (int) notedLwIds.stream().filter(id -> !requestLwIds.contains(id)).count();
        if (numMissingFromRequest > 0) {
            problems.add(pluralise("{#} labware that {was|were} part of run "
                    + run + " {is|are} missing from this request.", numMissingFromRequest));
        }
    }

    /**
     * Records the operations
     * @param user user responsible for request
     * @param opType type of operation to record
     * @param qcls parts of request for each labware
     * @param lwMap the indicated labware mapped from barcodes
     * @param workMap the indicated work linked from work numbers
     * @param commentMap the indicated comments linked from ids
     * @param terminatedComment comment used to indicate the thing was terminated early
     * @return the labware and operations requested
     */
    public OperationResult record(User user, OperationType opType, List<QCLabware> qcls,
                                  UCMap<Labware> lwMap, UCMap<Work> workMap, Map<Integer, Comment> commentMap,
                                  Comment terminatedComment) {
        final UCMap<Operation> lwOps = new UCMap<>(qcls.size());
        final List<Operation> opsToSave = new ArrayList<>();
        for (QCLabware qcl : qcls) {
            Labware lw = lwMap.get(qcl.getBarcode());
            Operation op = opService.createOperationInPlace(opType, user, lw, null, null);
            lwOps.put(lw.getBarcode(), op);
            if (qcl.getCompletion()!=null) {
                op.setPerformed(qcl.getCompletion());
                opsToSave.add(op);
            }
        }
        if (!opsToSave.isEmpty()) {
            opRepo.saveAll(opsToSave);
        }
        linkWorks(qcls, workMap, lwOps);
        linkComments(qcls, commentMap, lwOps, lwMap, terminatedComment);
        saveNotes(qcls, lwOps, lwMap);
        return assembleResult(qcls, lwOps, lwMap);
    }

    /**
     * Links the works to the operations
     * @param qcls request
     * @param workMap map of work from work number
     * @param lwOps map of operations from labware barcode
     */
    public void linkWorks(List<QCLabware> qcls, UCMap<Work> workMap, UCMap<Operation> lwOps) {
        final UCMap<List<Operation>> wnOps = new UCMap<>(workMap.size());
        for (QCLabware qcl : qcls) {
            if (!nullOrEmpty(qcl.getWorkNumber())) {
                wnOps.computeIfAbsent(qcl.getWorkNumber(), k -> new ArrayList<>()).add(lwOps.get(qcl.getBarcode()));
            }
        }
        wnOps.forEach((wn, ops) -> {
            Work work = workMap.get(wn);
            workService.link(work, ops);
        });
    }

    /**
     * Links the indicated comments to the operations and labware
     * @param qcls request
     * @param commentMap map of comments from their ids
     * @param lwOps map of operations from their labware barcode
     * @param lwMap map of labware from barcodes
     * @param terminatedComment comment to indicate the thing was terminated early
     */
    public void linkComments(List<QCLabware> qcls, Map<Integer, Comment> commentMap,
                             UCMap<Operation> lwOps, UCMap<Labware> lwMap, Comment terminatedComment) {
        List<OperationComment> opcoms = new ArrayList<>();
        for (QCLabware qcl : qcls) {
            final Labware lw = lwMap.get(qcl.getBarcode());
            final Operation op = lwOps.get(qcl.getBarcode());
            if (terminatedComment != null) {
                opcoms.add(new OperationComment(null, terminatedComment, op.getId(), null, null, lw.getId()));
            }
            if (!nullOrEmpty(qcl.getComments())) {
                qcl.getComments().forEach(id -> {
                    Comment comment = commentMap.get(id);
                    opcoms.add(new OperationComment(null, comment, op.getId(), null, null, lw.getId()));
                });
            }
            if (!nullOrEmpty(qcl.getSampleComments())) {
                qcl.getSampleComments().forEach(sc -> {
                    Comment comment = commentMap.get(sc.getCommentId());
                    Slot slot = lw.getSlot(sc.getAddress());
                    opcoms.add(new OperationComment(null, comment, op.getId(), sc.getSampleId(), slot.getId(), null));
                });
            }
        }
        if (!opcoms.isEmpty()) {
            opComRepo.saveAll(opcoms);
        }
    }

    /**
     * Saves run names as notes
     * @param qcls the request
     * @param lwOps the new operations, mapped from lw barcode
     * @param lwMap the labware, mapped from barcode
     */
    public void saveNotes(List<QCLabware> qcls, UCMap<Operation> lwOps, UCMap<Labware> lwMap) {
        UCMap<String> noteValues = new UCMap<>();
        qcls.stream()
                .filter(qcl -> !nullOrEmpty(qcl.getRunName()))
                .forEach(qcl -> noteValues.put(qcl.getBarcode(), qcl.getRunName()));
        if (!noteValues.isEmpty()) {
            lwNoteService.createNotes(RUN_NAME, lwMap, lwOps, noteValues);
        }
    }

    /**
     * Assembles an OperationResult from the operations and labware.
     * @param qcls the request that describes the operations
     * @param lwOps the created operations mapped from labware barcodes
     * @param lwMap the indicated labware mapped from its barcodes
     * @return the labware and operations requested
     */
    public OperationResult assembleResult(List<QCLabware> qcls, UCMap<Operation> lwOps, UCMap<Labware> lwMap) {
        List<Operation> ops = new ArrayList<>(qcls.size());
        List<Labware> lws = new ArrayList<>(qcls.size());
        for (QCLabware qcl : qcls) {
            ops.add(lwOps.get(qcl.getBarcode()));
            lws.add(lwMap.get(qcl.getBarcode()));
        }
        return new OperationResult(ops, lws);
    }
}
