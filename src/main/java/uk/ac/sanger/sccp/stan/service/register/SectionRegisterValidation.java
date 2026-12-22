package uk.ac.sanger.sccp.stan.service.register;

import uk.ac.sanger.sccp.stan.model.*;
import uk.ac.sanger.sccp.stan.repo.*;
import uk.ac.sanger.sccp.stan.request.register.*;
import uk.ac.sanger.sccp.stan.service.*;
import uk.ac.sanger.sccp.stan.service.sanitiser.Sanitiser;
import uk.ac.sanger.sccp.stan.service.work.WorkService;
import uk.ac.sanger.sccp.utils.UCMap;

import java.util.*;
import java.util.function.*;
import java.util.stream.Stream;

import static java.util.stream.Collectors.toSet;
import static uk.ac.sanger.sccp.utils.BasicUtils.*;
import static uk.ac.sanger.sccp.utils.UCMap.toUCMap;

/**
 * Validation helper for section registration.
 * @author dr6
 */
public class SectionRegisterValidation {
    private final Set<String> problems = new LinkedHashSet<>();
    private final SectionRegisterRequest request;

    private final DonorRepo donorRepo;
    private final SpeciesRepo speciesRepo;
    private final LabwareTypeRepo lwTypeRepo;
    private final LabwareRepo lwRepo;
    private final HmdmcRepo hmdmcRepo;
    private final TissueTypeRepo tissueTypeRepo;
    private final FixativeRepo fixativeRepo;
    private final CellClassRepo cellClassRepo;
    private final MediumRepo mediumRepo;
    private final TissueRepo tissueRepo;
    private final BioStateRepo bioStateRepo;
    private final SlotRegionService slotRegionService;
    private final BioRiskService bioRiskService;
    private final WorkService workService;
    private final Validator<String> externalBarcodeValidator;
    private final Validator<String> donorNameValidator;
    private final Validator<String> externalNameValidator;
    private final Validator<String> visiumLpBarcodeValidator;
    private final Validator<String> xeniumBarcodeValidator;
    private final Validator<String> tissueAdhesionBarcodeValidator;
    private final Validator<String> replicateValidator;
    private final Validator<String> slideLotValidator;
    private final Validator<String> sectionValidator;
    private final Sanitiser<String> thicknessSanitiser;


    public SectionRegisterValidation(SectionRegisterRequest request,
                                     DonorRepo donorRepo, SpeciesRepo speciesRepo, LabwareTypeRepo lwTypeRepo,
                                     LabwareRepo lwRepo, HmdmcRepo hmdmcRepo,
                                     TissueTypeRepo tissueTypeRepo, FixativeRepo fixativeRepo, CellClassRepo cellClassRepo,
                                     MediumRepo mediumRepo, TissueRepo tissueRepo, BioStateRepo bioStateRepo,
                                     SlotRegionService slotRegionService, BioRiskService bioRiskService, WorkService workService,
                                     Validator<String> externalBarcodeValidator, Validator<String> donorNameValidator,
                                     Validator<String> externalNameValidator, Validator<String> replicateValidator,
                                     Validator<String> visiumLpBarcodeValidator, Validator<String> xeniumBarcodeValidator,
                                     Validator<String> tissueAdhesionBarcodeValidator,
                                     Validator<String> slideLotValidator, Validator<String> sectionValidator,
                                     Sanitiser<String> thicknessSanitiser) {
        this.request = request;
        this.donorRepo = donorRepo;
        this.speciesRepo = speciesRepo;
        this.lwTypeRepo = lwTypeRepo;
        this.lwRepo = lwRepo;
        this.hmdmcRepo = hmdmcRepo;
        this.tissueTypeRepo = tissueTypeRepo;
        this.fixativeRepo = fixativeRepo;
        this.mediumRepo = mediumRepo;
        this.cellClassRepo = cellClassRepo;
        this.tissueRepo = tissueRepo;
        this.bioStateRepo = bioStateRepo;
        this.slotRegionService = slotRegionService;
        this.bioRiskService = bioRiskService;
        this.workService = workService;
        this.externalBarcodeValidator = externalBarcodeValidator;
        this.donorNameValidator = donorNameValidator;
        this.externalNameValidator = externalNameValidator;
        this.replicateValidator = replicateValidator;
        this.visiumLpBarcodeValidator = visiumLpBarcodeValidator;
        this.xeniumBarcodeValidator = xeniumBarcodeValidator;
        this.tissueAdhesionBarcodeValidator = tissueAdhesionBarcodeValidator;
        this.slideLotValidator = slideLotValidator;
        this.sectionValidator = sectionValidator;
        this.thicknessSanitiser = thicknessSanitiser;
    }

    public ValidatedSections validate() {
        checkEmpty();
        UCMap<Donor> donors = validateDonors();
        UCMap<LabwareType> lwTypes = validateLabwareTypes();
        validateBarcodes(lwTypes);
        validateLots();
        UCMap<Tissue> tissues = validateTissues(donors);
        UCMap<Sample> samples = validateSamples(tissues);
        UCMap<SlotRegion> regions = validateRegions();
        UCMap<BioRisk> risks = validateBioRisks();
        final String workNumber = request.getWorkNumber();
        Work work = workNumber==null ? null : workService.validateUsableWork(this.problems, workNumber);
        if (!problems.isEmpty()) {
            return null;
        }
        return new ValidatedSections(lwTypes, donors, samples, regions, risks, work);
    }

    public void checkEmpty() {
        if (request.getLabware().isEmpty()) {
            addProblem("No labware specified in request.");
        } else if (request.getLabware().stream().anyMatch(lw -> nullOrEmpty(lw.getContents()))) {
            addProblem("Labware requested without contents.");
        }
    }

    /**
     * Checks donors, life stages and species.
     * Creates a map of donor name (upper case) to donor.
     * The donors in the map are the ones loaded from the database; and where they don't exist yet,
     * they are new unpersisted donor object.
     * Problems are added to the internal problem collection.
     * @return a map of donor name (upper case) to donors.
     */
    public UCMap<Donor> validateDonors() {
        UCMap<Donor> donorMap = loadAllFromSectionsToStringMap(request, SectionRegisterContent::getDonorIdentifier,
                Donor::getDonorName, donorRepo::findAllByDonorNameIn);
        UCMap<Species> speciesMap = loadAllFromSectionsToStringMap(request, SectionRegisterContent::getSpecies,
                Species::getName, speciesRepo::findAllByNameIn);

        checkEntitiesEnabled(speciesMap.values(), "Species", Species::getName);

        for (SectionRegisterContent content : contents()) {
            boolean skip = false;
            Species species = null;
            if (nullOrEmpty(content.getDonorIdentifier())) {
                skip = true;
                addProblem("Missing donor identifier.");
            } else if (donorNameValidator !=null) {
                donorNameValidator.validate(content.getDonorIdentifier(), this::addProblem);
            }
            if (nullOrEmpty(content.getSpecies())) {
                addProblem("Missing species.");
            } else {
                species = speciesMap.get(content.getSpecies());
                if (species==null) {
                    addProblem("Unknown species: "+repr(content.getSpecies()));
                }
            }
            if (skip) {
                continue;
            }
            String donorName = content.getDonorIdentifier();
            Donor donor = donorMap.get(donorName);
            if (donor==null) {
                donor = new Donor(null, content.getDonorIdentifier(), content.getLifeStage(), species);
                donorMap.put(donorName, donor);
            } else {
                if (content.getLifeStage()!=donor.getLifeStage()) {
                    if (donor.getId()!=null) {
                        addProblem("Wrong life stage given for existing donor "+donor.getDonorName());
                    } else {
                        addProblem("Multiple different life stages specified for donor "+donor.getDonorName());
                    }
                }
                if (species!=null && !species.equals(donor.getSpecies())) {
                    if (donor.getId()!=null) {
                        addProblem("Wrong species given for existing donor "+donor.getDonorName());
                    } else if (donor.getSpecies()!=null) {
                        addProblem("Multiple different species specified for donor "+donor.getDonorName());
                    } else {
                        donor.setSpecies(species);
                    }
                }
            }
        }
        return donorMap;
    }

    /**
     * Checks labware types and addresses.
     */
    public UCMap<LabwareType> validateLabwareTypes() {
        Set<String> lwTypeNames = request.getLabware().stream()
                .map(SectionRegisterLabware::getLabwareType)
                .filter(s -> !nullOrEmpty(s))
                .collect(toSet());
        UCMap<LabwareType> lwTypeMap = lwTypeRepo.findAllByNameIn(lwTypeNames).stream()
                .collect(toUCMap(LabwareType::getName));

        for (var lw : request.getLabware()) {
            final String ltName = lw.getLabwareType();
            if (nullOrEmpty(ltName)) {
                addProblem("Missing labware type.");
                continue;
            }
            LabwareType lt = lwTypeMap.get(ltName);
            if (lt==null) {
                addProblem("Unknown labware type "+repr(ltName));
                continue;
            }
            for (var content : lw.getContents()) {
                if (nullOrEmpty(content.getAddresses())) {
                    addProblem("Missing slot address.");
                    continue;
                }
                Set<Address> seen = new HashSet<>(content.getAddresses().size());
                boolean custom = LabwareService.customSizeLabwareType(lt.getName());
                int maxRow = 0, maxColumn = 0;
                for (Address address : content.getAddresses()) {
                    if (address == null) {
                        addProblem("Missing slot address.");
                    } else if (!seen.add(address)) {
                        addProblem("Slot address %s given multiple times for the same section.", address);
                    } else if (custom) {
                        maxRow = Math.max(maxRow, address.getRow());
                        maxColumn = Math.max(maxColumn, address.getColumn());
                    } else if (lt.indexOf(address) < 0) {
                        addProblem("Invalid address %s in labware type %s.", address, lt.getName());
                    }
                }
                if (custom && (maxRow > LabwareService.MAX_ROWS || maxColumn > LabwareService.MAX_COLS)) {
                    addProblem(String.format("Required layout (%s rows, %s columns) is too big.", maxRow, maxColumn));
                }
            }
        }
        // Allow duplicate addresses across different sections but not in the same section
        return lwTypeMap;
    }

    /** Checks the labware lot numbers, if present */
    public void validateLots() {
        for (var srl : request.getLabware()) {
            String lot = srl.getLot();
            if (lot==null) {
                continue;
            }
            lot = trimToNull(lot.toUpperCase());
            srl.setLot(lot);
            if (lot != null) {
                slideLotValidator.validate(lot, this::addProblem);
            }
        }
    }

    public String findBarcodeProblem(String barcode, Set<String> seen) {
        String upper = barcode.toUpperCase();
        if (!seen.add(upper)) {
            return "Repeated barcode{s}";
        }
        if (upper.startsWith("STAN-") || upper.startsWith("STO-")) {
            return "Invalid external barcode prefix";
        }
        if (lwRepo.existsByExternalBarcode(upper)) {
            return "External barcode{s} already used";
        }
        if (lwRepo.existsByBarcode(upper)) {
            return "Labware barcode{s} already used";
        }
        return null;
    }

    public void validateBarcodes(UCMap<LabwareType> lwTypes) {
        final Map<String, Set<String>> bcProblemMap = new HashMap<>();
        Set<String> seenBarcodes = new LinkedHashSet<>();
        boolean missing = false;
        BiConsumer<String, String> bcProblem = (problem, bc) ->
                bcProblemMap.computeIfAbsent(problem, k -> new LinkedHashSet<>()).add(bc);
        checkForPrebarcodeMismatch();
        for (var lw : request.getLabware()) {
            String bc = lw.getExternalBarcode();
            if (nullOrEmpty(bc)) {
                missing = true;
                continue;
            }
            boolean separatePrebarcode = !(nullOrEmpty(lw.getPreBarcode()) || lw.getPreBarcode().equalsIgnoreCase(bc));
            Validator<String> bcVal;
            if ("Visium LP".equalsIgnoreCase(lw.getLabwareType())) {
                bcVal = visiumLpBarcodeValidator;
            } else if ("xenium".equalsIgnoreCase(lw.getLabwareType())) {
                bcVal = xeniumBarcodeValidator;
            } else if ("tissue adhesion slide".equalsIgnoreCase(lw.getLabwareType())) {
                bcVal = tissueAdhesionBarcodeValidator;
            } else {
                bcVal = externalBarcodeValidator;
            }

            String problem = findBarcodeProblem(bc, seenBarcodes);
            if (problem!=null) {
                bcProblem.accept(problem, bc);
            } else if (separatePrebarcode) {
                externalBarcodeValidator.validate(bc, this::addProblem);
            } else {
                bcVal.validate(bc, this::addProblem);
            }
            String pbc = lw.getPreBarcode();
            if (!nullOrEmpty(pbc) && !pbc.equalsIgnoreCase(bc)) {
                problem = findBarcodeProblem(pbc, seenBarcodes);
                if (problem!=null) {
                    bcProblem.accept(problem, pbc);
                } else {
                    bcVal.validate(pbc, this::addProblem);
                }
                LabwareType lt = lwTypes.get(lw.getLabwareType());
                if (lt!=null && !lt.isPrebarcoded()) {
                    addProblem("Prebarcode not expected for labware type "+lt.getName()+".");
                }
            }
        }
        if (missing) {
            addProblem("Missing external barcode.");
        }
        for (var entry : bcProblemMap.entrySet()) {
            String problem = entry.getKey();
            Set<String> bcs = entry.getValue();
            addProblem(pluralise(problem, bcs.size())+": "+bcs);
        }
    }

    /** Add an explicit error message for disagreement between external barcode and prebarcode */
    public void checkForPrebarcodeMismatch() {
        Set<String> seenPrebarcodes = new HashSet<>(request.getLabware().size());
        boolean foundDupe = false;
        boolean isXenium = false;
        for (var lw : request.getLabware()) {
            String bc = lw.getPreBarcode();
            if (!nullOrEmpty(bc) && !seenPrebarcodes.add(bc.toUpperCase())) {
                foundDupe = true;
                isXenium = (lw.getLabwareType()!=null && lw.getLabwareType().equalsIgnoreCase("xenium"));
                break;
            }
        }
        if (foundDupe) {
            String prebarcodeDesc = isXenium ? "Xenium barcode" : "prebarcode";
            addProblem("Entries referring to the same labware should have the same external slide ID and " +
                    "the same %s. Entries referring to different labware should have different external " +
                    "slide ID and different %s.", prebarcodeDesc, prebarcodeDesc);
        }
    }

    // Yikes, this method is big.
    public UCMap<Tissue> validateTissues(UCMap<Donor> donorMap) {
        UCMap<Hmdmc> hmdmcMap = loadAllFromSectionsToStringMap(request, SectionRegisterContent::getHmdmc,
                Hmdmc::getHmdmc, hmdmcRepo::findAllByHmdmcIn);
        checkEntitiesEnabled(hmdmcMap.values(), "HuMFre number", Hmdmc::getHmdmc);
        UCMap<TissueType> tissueTypeMap = loadAllFromSectionsToStringMap(request, SectionRegisterContent::getTissueType,
                TissueType::getName, tissueTypeRepo::findAllByNameIn);
        UCMap<Fixative> fixativeMap = loadAllFromSectionsToStringMap(request, SectionRegisterContent::getFixative,
                Fixative::getName, fixativeRepo::findAllByNameIn);
        UCMap<Medium> mediumMap = loadAllFromSectionsToStringMap(request, SectionRegisterContent::getMedium,
                Medium::getName, mediumRepo::findAllByNameIn);
        UCMap<Tissue> existingTissueMap = loadAllFromSectionsToStringMap(request, SectionRegisterContent::getExternalIdentifier,
                Tissue::getExternalName, tissueRepo::findAllByExternalNameIn);
        UCMap<CellClass> cellClassMap = loadAllFromSectionsToStringMap(request, SectionRegisterContent::getCellClass,
                CellClass::getName, cellClassRepo::findAllByNameIn);

        List<String> disabledTissueTypes = tissueTypeMap.values().stream()
                .filter(tt -> !tt.isEnabled())
                .map(TissueType::getName)
                .toList();
        if (!disabledTissueTypes.isEmpty()) {
            addProblem("Tissue type is disabled: "+disabledTissueTypes);
        }

        final Map<String, Set<String>> problemMap = new HashMap<>();
        BiConsumer<String, String> problemFn = (problem, bc) ->
                problemMap.computeIfAbsent(problem, k -> new LinkedHashSet<>()).add(bc);

        UCMap<Tissue> tissueMap = new UCMap<>();
        final Set<String> seenExternalNames = new HashSet<>();
        for (var content : contents()) {
            CellClass cellClass = loadItem(content.getCellClass(), cellClassMap, "Missing cell class",
                    "Unknown cell class{es}", problemFn);
            String hmdmcString = content.getHmdmc();
            boolean needHmdmc, needNoHmdmc;
            if (nullOrEmpty(content.getSpecies())) {
                needHmdmc = needNoHmdmc = false;
            } else {
                needNoHmdmc = !Species.isHumanName(content.getSpecies());
                needHmdmc = !needNoHmdmc && cellClass!=null && cellClass.isHmdmcRequired();
            }
            Hmdmc hmdmc;
            if (nullOrEmpty(hmdmcString)) {
                if (needHmdmc) {
                    addProblem("Missing HuMFre number.");
                }
                hmdmc = null;
            } else {
                if (needNoHmdmc) {
                    addProblem("Unexpected HuMFre number received for non-human tissue.");
                }
                hmdmc = hmdmcMap.get(hmdmcString);
                if (hmdmc==null) {
                    problemFn.accept("Unknown HuMFre number{s}", hmdmcString);
                }
            }

            String externalIdentifier = content.getExternalIdentifier();
            if (nullOrEmpty(externalIdentifier)) {
                addProblem("Missing external identifier.");
            } else if (!seenExternalNames.add(externalIdentifier.toUpperCase())) {
                problemFn.accept("Repeated external identifier{s}", externalIdentifier);
            } else {
                externalNameValidator.validate(externalIdentifier, this::addProblem);
                if (existingTissueMap.get(externalIdentifier)!=null) {
                    problemFn.accept("External identifier{s} already in use", externalIdentifier);
                }
            }

            TissueType tissueType = loadItem(content.getTissueType(), tissueTypeMap, "Missing tissue type.",
                    "Unknown tissue type{s}", problemFn);

            Integer slCode = content.getSpatialLocation();
            SpatialLocation spatialLocation = null;
            if (slCode==null) {
                addProblem("Missing spatial location.");
            } else if (tissueType!=null) {
                spatialLocation = tissueType.getSpatialLocations().stream()
                        .filter(sl -> slCode.equals(sl.getCode()))
                        .findAny()
                        .orElse(null);
                if (spatialLocation==null) {
                    problemFn.accept("Unknown spatial location{s}", slCode+" for "+tissueType.getName());
                } else if (tissueType.isEnabled() && !spatialLocation.isEnabled()) {
                    problemFn.accept("Disabled spatial location{s}", slCode+" for "+tissueType.getName());
                }
            }

            if (nullOrEmpty(content.getReplicateNumber())) {
                addProblem("Missing replicate number.");
            } else {
                replicateValidator.validate(content.getReplicateNumber(), this::addProblem);
            }

            Fixative fixative = loadItem(content.getFixative(), fixativeMap, "Missing fixative.",
                    "Unknown fixative{s}", problemFn);

            Medium medium = loadItem(content.getMedium(), mediumMap, "Missing medium.",
                    "Unknown medium{s}", problemFn);

            String donorName = content.getDonorIdentifier();
            Donor donor;
            if (nullOrEmpty(donorName)) {
                donor = null;
            } else {
                donor = donorMap.get(content.getDonorIdentifier());
            }

            if (donor==null || externalIdentifier==null || !problemMap.isEmpty() || !problems.isEmpty()) {
                continue;
            }

            Tissue tissue = new Tissue(null, externalIdentifier, content.getReplicateNumber().toLowerCase(),
                    spatialLocation, donor, medium, fixative, cellClass, hmdmc, null, null);
            tissueMap.put(externalIdentifier, tissue);
        }

        for (var entry : problemMap.entrySet()) {
            String problem = entry.getKey();
            var strings = entry.getValue();
            addProblem(pluralise(problem, strings.size())+": "+strings);
        }
        return tissueMap;
    }

    private <E> E loadItem(String string, UCMap<E> itemMap, String missingMsg, String unknownMsg,
                           BiConsumer<String, String> problemFn) {
        if (nullOrEmpty(string)) {
            addProblem(missingMsg);
            return null;
        }
        E item = itemMap.get(string);
        if (item==null) {
            problemFn.accept(unknownMsg, string);
        }
        return item;
    }

    public UCMap<Sample> validateSamples(UCMap<Tissue> tissueMap) {
        UCMap<Sample> sampleMap = new UCMap<>();
        Optional<BioState> bsOpt = bioStateRepo.findByName("Tissue");
        if (bsOpt.isEmpty()) {
            addProblem("Bio state \"Tissue\" not found.");
        }
        BioState bs = bsOpt.orElse(null);
        for (var content : contents()) {
            if (content.getSectionNumber()==null) {
                addProblem("Missing section number.");
            } else {
                sectionValidator.validate(content.getSectionNumber(), this::addProblem);
                content.setSectionNumber(content.getSectionNumber().toLowerCase());
            }
            if (content.getSectionThickness()!=null) {
                if (content.getSectionThickness().isBlank()) {
                    content.setSectionThickness(null);
                } else {
                    content.setSectionThickness(thicknessSanitiser.sanitise(problems, content.getSectionThickness()));
                }
            }
            if (!problems.isEmpty()) {
                continue;
            }
            String externalName = content.getExternalIdentifier();
            if (nullOrEmpty(externalName)) {
                continue;
            }
            Tissue tissue = tissueMap.get(externalName);
            if (tissue!=null) {
                sampleMap.put(externalName, new Sample(null, content.getSectionNumber(), tissue, bs));
            }
        }
        return sampleMap;
    }

    public UCMap<BioRisk> validateBioRisks() {
        return bioRiskService.loadAndValidateBioRisks(problems,
                request.getLabware().stream().flatMap(rl -> rl.getContents().stream()),
                SectionRegisterContent::getBioRiskCode, SectionRegisterContent::setBioRiskCode);
    }

    public UCMap<SlotRegion> validateRegions() {
        if (request.getLabware().stream()
                .anyMatch(this::anyMissingRegions)) {
            problems.add("Slot regions must be specified for each section in a shared slot.");
        }
        if (contentStream().allMatch(src -> nullOrEmpty(src.getRegion()))) {
            return new UCMap<>(0);
        }
        UCMap<SlotRegion> slotRegions = slotRegionService.loadSlotRegionMap(true);

        for (var srl : request.getLabware()) {
            Stream<Map.Entry<Address, String>> regionStream = srl.getContents().stream()
                    .filter(src -> !nullOrEmpty(src.getRegion()) && !nullOrEmpty(src.getAddresses()))
                    .flatMap(src -> src.getAddresses().stream()
                            .map(ad -> Map.entry(ad, src.getRegion())));
            problems.addAll(slotRegionService.validateSlotRegions(slotRegions, regionStream));
        }

        return slotRegions;
    }

    public boolean anyMissingRegions(SectionRegisterLabware srl) {
        return slotRegionService.anyMissingRegions(srl.getContents().stream()
                .filter(src -> !nullOrEmpty(src.getAddresses()))
                .flatMap(src -> src.getAddresses().stream()
                        .filter(Objects::nonNull)
                        .map(ad -> simpleEntry(ad, src.getRegion()))));
    }

    private Stream<SectionRegisterContent> contentStream() {
        return request.getLabware().stream().flatMap(lw -> lw.getContents().stream());
    }

    private Iterable<SectionRegisterContent> contents() {
        return () -> contentStream().iterator();
    }

    private void addProblem(String problem) {
        this.problems.add(problem);
    }

    private void addProblem(String format, Object... params) {
        addProblem(String.format(format, params));
    }

    public Set<String> getProblems() {
        return this.problems;
    }

    public void throwError() throws ValidationException {
        if (!problems.isEmpty()) {
            throw new ValidationException("The section register request could not be validated.", problems);
        }
    }

    private <E> UCMap<E> loadAllFromSectionsToStringMap(SectionRegisterRequest request,
                                                        Function<SectionRegisterContent, String> requestFunction,
                                                        Function<? super E, String> entityFunction,
                                                        Function<? super Set<String>, ? extends Collection<E>> lookupFunction) {
        Set<String> strings = request.getLabware().stream()
                .flatMap(lw -> lw.getContents().stream().map(requestFunction))
                .filter(s -> !nullOrEmpty(s))
                .collect(toSet());
        if (strings.isEmpty()) {
            return new UCMap<>(0);
        }
        return lookupFunction.apply(strings).stream().collect(toUCMap(entityFunction));
    }

    private <E extends HasEnabled> boolean checkEntitiesEnabled(Collection<? extends E> items, String name,
                                                        Function<? super E, String> stringFunction) {
        return checkEntitiesUsable(items, name+" not enabled: ", stringFunction, HasEnabled::isEnabled);
    }

    private <E> boolean checkEntitiesUsable(Collection<E> items, String message, Function<? super E, String> stringFunction,
                                       Predicate<? super E> enabledPredicate) {
        List<String> notUsable = items.stream()
                .filter(x -> x!=null && !enabledPredicate.test(x))
                .map(stringFunction)
                .sorted()
                .toList();
        if (notUsable.isEmpty()) {
            return true;
        }
        addProblem(message + notUsable);
        return false;
    }
}
