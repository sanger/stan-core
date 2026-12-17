package uk.ac.sanger.sccp.stan.service.operation.plan;

import org.jetbrains.annotations.NotNull;
import uk.ac.sanger.sccp.stan.model.*;
import uk.ac.sanger.sccp.stan.repo.*;
import uk.ac.sanger.sccp.stan.request.plan.*;
import uk.ac.sanger.sccp.stan.service.LabwareService;
import uk.ac.sanger.sccp.stan.service.Validator;
import uk.ac.sanger.sccp.stan.service.sanitiser.Sanitiser;
import uk.ac.sanger.sccp.utils.UCMap;

import java.util.*;
import java.util.stream.Stream;

import static java.util.stream.Collectors.toSet;
import static uk.ac.sanger.sccp.utils.BasicUtils.*;

/**
 * @author dr6
 */
public class PlanValidationImp implements PlanValidation {
    static final String TISSUE_ADH_LW_TYPE_UC = "TISSUE ADHESION SLIDE";
    static final Set<String> LOT_AND_COSTING_LW_TYPES_UC = Set.of(
            "VISIUM TO", "VISIUM LP", "VISIUM ADH", "XENIUM", TISSUE_ADH_LW_TYPE_UC
    );

    final LabwareRepo labwareRepo;
    final LabwareTypeRepo ltRepo;
    final OperationTypeRepo opTypeRepo;
    final Validator<String> visiumBarcodeValidator, xeniumBarcodeValidator, tissueAdhesionBarcodeValidator;

    final Validator<String> lotValidator;
    final Sanitiser<String> thicknessSanitiser;

    final PlanRequest request;
    final Set<String> problems = new LinkedHashSet<>();

    public PlanValidationImp(PlanRequest request, LabwareRepo labwareRepo, LabwareTypeRepo ltRepo,
                             OperationTypeRepo opTypeRepo, Validator<String> visiumBarcodeValidator,
                             Validator<String> xeniumBarcodeValidator,
                             Validator<String> tissueAdhesionBarcodeValidator,
                             Validator<String> lotValidator,
                             Sanitiser<String> thicknessSanitiser) {
        this.labwareRepo = labwareRepo;
        this.ltRepo = ltRepo;
        this.opTypeRepo = opTypeRepo;
        this.request = request;
        this.visiumBarcodeValidator = visiumBarcodeValidator;
        this.xeniumBarcodeValidator = xeniumBarcodeValidator;
        this.tissueAdhesionBarcodeValidator = tissueAdhesionBarcodeValidator;
        this.lotValidator = lotValidator;
        this.thicknessSanitiser = thicknessSanitiser;
    }

    @Override
    public Collection<String> validate() {
        OperationType opType = validateOperation();
        UCMap<Labware> sourceLwMap = validateSources(opType);
        validateDestinations(sourceLwMap);
        validateThickness();
        return problems;
    }

    /**
     * Checks the sources.
     * @param opType the type of operation
     */
    public UCMap<Labware> validateSources(OperationType opType) {
        UCMap<Labware> labwareMap = new UCMap<>();
        if (request.getLabware().isEmpty()) {
            return labwareMap;
        }
        Set<String> unfoundBarcodes = new LinkedHashSet<>();
        Set<String> destroyedBarcodes = new LinkedHashSet<>();
        Set<String> releasedBarcodes = new LinkedHashSet<>();
        Set<String> discardedBarcodes = new LinkedHashSet<>();
        Set<String> usedBarcodes = new LinkedHashSet<>();
        Set<String> frozenBarcodes = new LinkedHashSet<>();
        Map<Integer, Set<Integer>> sampleIdSectioningOrders = new HashMap<>();
        for (PlanRequestAction action : (Iterable<PlanRequestAction>) (actions()::iterator)) {
            PlanRequestSource source = action.getSource();
            if (source==null || source.getBarcode()==null || source.getBarcode().isEmpty()) {
                addProblem("Missing source barcode.");
                continue;
            }
            String barcode = source.getBarcode().toUpperCase();
            if (unfoundBarcodes.contains(barcode)) {
                continue;
            }
            Labware lw = labwareMap.get(barcode);
            if (lw==null) {
                Optional<Labware> optLw = labwareRepo.findByBarcode(barcode);
                if (optLw.isEmpty()) {
                    unfoundBarcodes.add(barcode);
                    continue;
                }
                lw = optLw.get();
                labwareMap.put(barcode, lw);
                if (lw.isDestroyed()) {
                    destroyedBarcodes.add(lw.getBarcode());
                } else if (lw.isReleased()) {
                    releasedBarcodes.add(lw.getBarcode());
                } else if (lw.isDiscarded()) {
                    discardedBarcodes.add(lw.getBarcode());
                } else if (lw.isUsed()) {
                    usedBarcodes.add(lw.getBarcode());
                } else if (lw.isFrozen()) {
                    frozenBarcodes.add(lw.getBarcode());
                }
            }
            Address address = (source.getAddress()==null ? new Address(1,1) : source.getAddress());
            if (lw.layout().indexOf(address) < 0) {
                addProblem("Labware %s (%s) has no slot at address %s.", barcode, lw.getLabwareType().getName(), address);
                continue;
            }
            Slot slot = lw.getSlot(address);
            Sample sample = slot.getSamples().stream().filter(sam -> sam.getId()==action.getSampleId())
                    .findAny().orElse(null);
            if (sample==null) {
                addProblem("Slot %s of labware %s does not contain a sample with ID %s.",
                        address, barcode, action.getSampleId());
            }
            if (action.getSectioningOrder()==null) {
                addProblem("Missing sectioning order.");
            }
            if (opType!=null && opType.sourceMustBeBlock() && !slot.isBlock()) {
                addProblem("Source %s,%s is not a block for operation %s.", action.getSource().getBarcode(), address,
                        opType.getName());
            } else if (opType!=null && !opType.canCreateSection() && sample!=null && sample.getSection()==null) {
                addProblem("Operation %s cannot create a section of sample %s.", opType.getName(), sample.getId());
            } else if (sample != null && action.getSectioningOrder() != null) {
                Set<Integer> secOrders = sampleIdSectioningOrders.computeIfAbsent(sample.getId(), k -> new HashSet<>());
                if (!secOrders.add(action.getSectioningOrder())) {
                    addProblem("Repeated sectioning order: %s from sample %s.", action.getSectioningOrder(), sample.getId());
                }
            }
        }
        if (!unfoundBarcodes.isEmpty()) {
            addProblem("Unknown labware barcode%s: %s", unfoundBarcodes.size()==1 ? "" : "s", unfoundBarcodes);
        }
        if (!releasedBarcodes.isEmpty()) {
            addProblem("Labware already released: "+releasedBarcodes);
        }
        if (!destroyedBarcodes.isEmpty()) {
            addProblem("Labware already destroyed: "+destroyedBarcodes);
        }
        if (!discardedBarcodes.isEmpty()) {
            addProblem("Labware already discarded: "+discardedBarcodes);
        }
        if (!usedBarcodes.isEmpty()) {
            addProblem("Labware already used: "+usedBarcodes);
        }
        if (!frozenBarcodes.isEmpty()) {
            addProblem("Labware is frozen: "+frozenBarcodes);
        }
        return labwareMap;
    }

    /**
     * Validates the format/presence of given prebarcode
     * @param barcode the barcode (may be null)
     * @param lt the labware type
     */
    public void validatePrebarcode(String barcode, LabwareType lt) {
        if (nullOrEmpty(barcode)) {
            if (lt.isPrebarcoded()) {
                addProblem("No barcode supplied for new labware of type "+lt.getName()+".");
            }
        } else if (!lt.isPrebarcoded()) {
            addProblem("Unexpected barcode supplied for new labware of type "+lt.getName()+".");
        } else {
            Validator<String> val = lt.isXenium() ? xeniumBarcodeValidator :
                    lt.getName().equalsIgnoreCase(TISSUE_ADH_LW_TYPE_UC) ? tissueAdhesionBarcodeValidator :
                    visiumBarcodeValidator;
            val.validate(barcode, this::addProblem);
        }
    }

    public void validateDestinations(UCMap<Labware> sourceLabwareMap) {
        if (request.getLabware().isEmpty()) {
            addProblem("No labware are specified in the plan request.");
            return;
        }
        UCMap<LabwareType> labwareTypeMap = new UCMap<>();
        Set<String> unknownTypes = new LinkedHashSet<>();
        Set<String> seenBarcodes = new HashSet<>();
        for (PlanRequestLabware plw : request.getLabware()) {
            boolean gotBarcode = !nullOrEmpty(plw.getBarcode());
            boolean alreadySeen = false;
            if (gotBarcode && !seenBarcodes.add(plw.getBarcode().toUpperCase())) {
                addProblem("Repeated barcode given for new labware: " + plw.getBarcode());
                alreadySeen = true;
            }

            String ltn = plw.getLabwareType();
            if (nullOrEmpty(ltn)) {
                addProblem("Missing labware type.");
                continue;
            }
            LabwareType lt = labwareTypeMap.get(ltn);
            if (lt==null) {
                if (unknownTypes.contains(ltn.toUpperCase())) {
                    continue;
                }
                Optional<LabwareType> optLt = ltRepo.findByName(ltn);
                if (optLt.isEmpty()) {
                    unknownTypes.add(ltn);
                    continue;
                }
                lt = optLt.get();
                labwareTypeMap.put(ltn, lt);
            }
            Layout layout = checkLayout(lt, plw.getNumRows(), plw.getNumColumns());
            // layout is the requested size of the destination labware, or null
            // if the requested layout is bad
            validatePrebarcode(plw.getBarcode(), lt);
            checkActions(plw, layout);
            checkSlotGroups(plw);
            if (gotBarcode && !alreadySeen && labwareRepo.existsByBarcode(plw.getBarcode())) {
                addProblem("Labware with the barcode "+plw.getBarcode()+" already exists in the database.");
            } else if (gotBarcode && !alreadySeen && labwareRepo.existsByExternalBarcode(plw.getBarcode())) {
                addProblem("Labware with the external barcode "+plw.getBarcode()+" already exists in the database.");
            }
            if (lt.getLabelType()!=null && lt.getLabelType().getName().equalsIgnoreCase("adh")) {
                if (layout != null && !hasDividedLayout(sourceLabwareMap, plw, layout, 1)) {
                    addProblem("Labware of type "+lt.getName()+" must have one tissue per row.");
                }
            }
        }
        if (!unknownTypes.isEmpty()) {
            addProblem("Unknown labware type%s: %s", unknownTypes.size()==1 ? "" : "s", unknownTypes);
        }
        validateLotAndCostings(labwareTypeMap);
    }

    public void validateThickness() {
        for (PlanRequestLabware prlw : request.getLabware()) {
            for (PlanRequestAction pra : prlw.getActions()) {
                String thickness = pra.getSampleThickness();
                if (thickness!=null) {
                    if (thickness.isBlank()) {
                        pra.setSampleThickness(null);
                    } else {
                        pra.setSampleThickness(thicknessSanitiser.sanitise(problems, thickness));
                    }
                }
            }
        }
    }

    private enum LotAndCostingProblem {
        Lot_number_not_expected,
        Costing_not_expected,
        Lot_number_required,
        Costing_required,
        ;

        void add(Map<LotAndCostingProblem, Set<String>> errors, LabwareType lt) {
            errors.computeIfAbsent(this, k -> new LinkedHashSet<>()).add(lt.getName());
        }

        @Override
        public String toString() {
            return this.name().replace('_',' ');
        }
    }

    public void validateLotAndCostings(UCMap<LabwareType> labwareTypeMap) {
        Map<LotAndCostingProblem, Set<String>> errors = new EnumMap<>(LotAndCostingProblem.class);
        for (var pl : request.getLabware()) {
            LabwareType lt = labwareTypeMap.get(pl.getLabwareType());
            if (lt==null) {
                continue;
            }
            if (expectLotAndCosting(lt)) {
                if (nullOrEmpty(pl.getLotNumber())) {
                    LotAndCostingProblem.Lot_number_required.add(errors, lt);
                } else {
                    lotValidator.validate(pl.getLotNumber(), this::addProblem);
                }
                if (pl.getCosting()==null) {
                    LotAndCostingProblem.Costing_required.add(errors, lt);
                }
            } else {
                if (!nullOrEmpty(pl.getLotNumber())) {
                    LotAndCostingProblem.Lot_number_not_expected.add(errors, lt);
                }
                if (pl.getCosting()!=null) {
                    LotAndCostingProblem.Costing_not_expected.add(errors, lt);
                }
            }
        }
        for (var entry : errors.entrySet()) {
            var names = entry.getValue();
            if (names!=null && !names.isEmpty()) {
                var problem = entry.getKey();
                addProblem(problem + pluralise(" for labware type{s}: ", names.size()) + names);
            }
        }

    }

    /** Does the given non-null labware type expect a lot number and costing? */
    public boolean expectLotAndCosting(@NotNull LabwareType lt) {
        return LOT_AND_COSTING_LW_TYPES_UC.contains(lt.getName().toUpperCase());
    }

    public OperationType validateOperation() {
        if (request.getOperationType()==null || request.getOperationType().isEmpty()) {
            addProblem("No operation type specified.");
            return null;
        }
        Optional<OperationType> optOpType = opTypeRepo.findByName(request.getOperationType());
        if (optOpType.isEmpty()) {
            addProblem("Unknown operation type: "+request.getOperationType());
            return null;
        }
        OperationType opType = optOpType.get();
        if (!opType.canPrelabel()) {
            addProblem("You cannot prelabel for operation type %s.", opType.getName());
        }
        return opType;
    }

    // We are going to disallow the same sample being transferred into the same slot
    //  in several ways, because it is too complicated to handle
    record SectionKey(int sourceSampleId, Address destAddress) {
        static Stream<SectionKey> from(PlanRequestAction action) {
            final int sourceSampleId = action.getSampleId();
            return action.getAddresses().stream()
                    .map(ad -> new SectionKey(sourceSampleId, ad));
        }
    }

    public Layout checkLayout(LabwareType lt, Integer numRows, Integer numColumns) {
        numRows = coalesce(numRows, lt.getNumRows());
        numColumns = coalesce(numColumns, lt.getNumColumns());
        boolean customRows = (numRows != lt.getNumRows());
        boolean customCols = (numColumns != lt.getNumColumns());
        if (!customRows && !customCols) {
            return lt.layout();
        }
        if (!LabwareService.customSizeLabwareType(lt.getName())) {
            addProblem("Labware type %s does not support custom size.", lt.getName());
            return null;
        }
        boolean valid = true;
        if (customRows && numRows > LabwareService.MAX_ROWS) {
            addProblem("Too many rows requested in labware: "+numRows);
            valid = false;
        } else if (customRows && numRows < 1) {
            addProblem("Invalid number of rows requested in labware: "+numRows);
            valid = false;
        }
        if (customCols && numColumns > LabwareService.MAX_COLS) {
            addProblem("Too many columns requested in labware: "+numColumns);
            valid = false;
        } else if (customCols && numColumns < 1) {
            addProblem("Invalid number of columns requested in labware: "+numColumns);
            valid = false;
        }
        if (!valid) {
            return null;
        }
        return new Layout(numRows, numColumns);
    }

    public void checkActions(PlanRequestLabware lw, Layout layout) {
        if (lw.getActions().isEmpty()) {
            addProblem("No actions specified for labware %s.", lwErrorDesc(lw));
            return;
        }
        final Set<SectionKey> seenSectionKeys = new HashSet<>();
        for (PlanRequestAction ac : lw.getActions()) {
            if (nullOrEmpty(ac.getAddresses())) {
                addProblem("Missing destination address.");
                continue;
            }
            if (layout != null) {
                Set<Address> invalidAddresses = ac.getAddresses().stream()
                        .filter(ad -> layout.indexOf(ad) < 0)
                        .collect(toSet());
                if (!invalidAddresses.isEmpty()) {
                    addProblem("Invalid address given for %s: %s",
                            layout, invalidAddresses);
                }
            }
            SectionKey.from(ac).forEach(sk -> {
                if (!seenSectionKeys.add(sk)) {
                    addProblem("Duplicate actions transfer sample ID %s into slot %s of labware %s.",
                            sk.sourceSampleId(), sk.destAddress(), lwErrorDesc(lw));
                }
            });
        }
    }

    /** Looks for cases where slot groups are specified that overlap but do not match. */
    void checkSlotGroups(PlanRequestLabware prl) {
        if (nullOrEmpty(prl.getActions())) {
            return;
        }
        final Set<Set<Address>> addressGroups = new HashSet<>();
        boolean anyOverlaps = false;
        for (PlanRequestAction ac : prl.getActions()) {
            if (nullOrEmpty(ac.getAddresses())) {
                continue;
            }
            Set<Address> addressGroup = new HashSet<>(ac.getAddresses());
            Optional<Set<Address>> matchingGroup = addressGroups.stream()
                    .filter(g -> !Collections.disjoint(addressGroup, g))
                    .findAny();
            if (matchingGroup.isEmpty()) {
                addressGroups.add(addressGroup);
            } else if (!matchingGroup.get().equals(addressGroup)) {
                anyOverlaps = true;
                break;
            }
        }
        if (anyOverlaps) {
            addProblem("There are overlapping slot groups given for labware "+lwErrorDesc(prl)+".");
        }
    }

    /**
     * Are rows laid out with only one tissue on each row?
     * @param sourceLwMap look up source labware from barcode
     * @param lw the specification of the destination labware
     * @param layout the size of the destination labware
     * @param rowsPerGroup number of rows expected for each tissue
     * @return true if the layout is divided as expected, false otherwise
     */
    public boolean hasDividedLayout(UCMap<Labware> sourceLwMap, PlanRequestLabware lw, Layout layout, int rowsPerGroup) {
        final int numGroups = layout.numRows() / rowsPerGroup;
        Tissue[] tissues = new Tissue[numGroups];
        for (var pa : lw.getActions()) {
            if (nullOrEmpty(pa.getAddresses()) || pa.getSource()==null || pa.getSource().getBarcode()==null) {
                continue;
            }
            for (Address ad : pa.getAddresses()) {
                int tissueIndex = (ad.getRow() - 1) / rowsPerGroup;
                if (tissueIndex < 0 || tissueIndex >= numGroups) {
                    continue; // must be invalid address, which is handled elsewhere
                }
                Labware sourceLabware = sourceLwMap.get(pa.getSource().getBarcode());
                if (sourceLabware == null) {
                    continue;
                }
                Address sourceAddress = pa.getSource().getAddress();
                if (sourceAddress == null) {
                    sourceAddress = new Address(1, 1);
                }
                Slot sourceSlot = sourceLabware.optSlot(sourceAddress).orElse(null);
                if (sourceSlot == null) {
                    continue;
                }
                Sample sample = sourceSlot.getSamples().stream()
                        .filter(sam -> sam.getId() == pa.getSampleId())
                        .findAny().orElse(null);
                if (sample == null) {
                    continue;
                }
                Tissue tissue = sample.getTissue();
                if (tissues[tissueIndex] == null) {
                    tissues[tissueIndex] = tissue;
                } else if (!tissues[tissueIndex].equals(tissue)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static String lwErrorDesc(PlanRequestLabware lw) {
        if (!nullOrEmpty(lw.getBarcode())) {
            return lw.getBarcode();
        }
        if (!nullOrEmpty(lw.getLabwareType())) {
            return "of type "+lw.getLabwareType();
        }
        return "of unspecified type";
    }

    private Stream<PlanRequestAction> actions() {
        return request.getLabware().stream().flatMap(rl -> rl.getActions().stream());
    }

    private void addProblem(String problem) {
        problems.add(problem);
    }

    private void addProblem(String format, Object... args) {
        addProblem(String.format(format, args));
    }
}
