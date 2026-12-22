package uk.ac.sanger.sccp.stan.service.register;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import uk.ac.sanger.sccp.stan.repo.*;
import uk.ac.sanger.sccp.stan.request.register.BlockRegisterRequest;
import uk.ac.sanger.sccp.stan.request.register.SectionRegisterRequest;
import uk.ac.sanger.sccp.stan.service.*;
import uk.ac.sanger.sccp.stan.service.sanitiser.Sanitiser;
import uk.ac.sanger.sccp.stan.service.work.WorkService;

/**
 * Factory for {@link RegisterValidation}
 * @author dr6
 */
@Component
public class RegisterValidationFactory {
    private final DonorRepo donorRepo;
    private final HmdmcRepo hmdmcRepo;
    private final TissueTypeRepo ttRepo;
    private final LabwareTypeRepo ltRepo;
    private final MediumRepo mediumRepo;
    private final FixativeRepo fixativeRepo;
    private final TissueRepo tissueRepo;
    private final SpeciesRepo speciesRepo;
    private final LabwareRepo labwareRepo;
    private final BioStateRepo bioStateRepo;
    private final CellClassRepo cellClassRepo;
    private final Validator<String> donorNameValidator;
    private final Validator<String> externalNameValidator;
    private final Validator<String> externalBarcodeValidator;
    private final Validator<String> visiumLpSlideBarcodeValidator;
    private final Validator<String> tissueAdhesionBarcodeValidator;
    private final Validator<String> xeniumBarcodeValidator;
    private final Validator<String> replicateValidator;
    private final Validator<String> slideLotValidator;
    private final Validator<String> sectionValidator;
    private final Sanitiser<String> thicknessSanitiser;
    private final BlockFieldChecker blockFieldChecker;
    private final SlotRegionService slotRegionService;
    private final BioRiskService bioRiskService;
    private final WorkService workService;

    @Autowired
    public RegisterValidationFactory(DonorRepo donorRepo, HmdmcRepo hmdmcRepo, TissueTypeRepo ttRepo,
                                     LabwareTypeRepo ltRepo, MediumRepo mediumRepo,
                                     FixativeRepo fixativeRepo, TissueRepo tissueRepo, SpeciesRepo speciesRepo,
                                     LabwareRepo labwareRepo, BioStateRepo bioStateRepo, CellClassRepo cellClassRepo,
                                     @Qualifier("donorNameValidator") Validator<String> donorNameValidator,
                                     @Qualifier("externalNameValidator") Validator<String> externalNameValidator,
                                     @Qualifier("externalBarcodeValidator") Validator<String> externalBarcodeValidator,
                                     @Qualifier("visiumLPBarcodeValidator") Validator<String> visiumLpSlideBarcodeValidator,
                                     @Qualifier("tissueAdhesionBarcodeValidator") Validator<String> tissueAdhesionBarcodeValidator,
                                     @Qualifier("xeniumBarcodeValidator") Validator<String> xeniumBarcodeValidator,
                                     @Qualifier("thicknessSanitiser") Sanitiser<String> thicknessSanitiser,
                                     @Qualifier("slideLotValidator") Validator<String> slideLotValidator,
                                     @Qualifier("replicateValidator") Validator<String> replicateValidator,
                                     @Qualifier("sectionValidator") Validator<String> sectionValidator,
                                     BlockFieldChecker blockFieldChecker,
                                     SlotRegionService slotRegionService, BioRiskService bioRiskService, WorkService workService) {
        this.donorRepo = donorRepo;
        this.hmdmcRepo = hmdmcRepo;
        this.ttRepo = ttRepo;
        this.ltRepo = ltRepo;
        this.mediumRepo = mediumRepo;
        this.fixativeRepo = fixativeRepo;
        this.tissueRepo = tissueRepo;
        this.speciesRepo = speciesRepo;
        this.labwareRepo = labwareRepo;
        this.bioStateRepo = bioStateRepo;
        this.cellClassRepo = cellClassRepo;
        this.donorNameValidator = donorNameValidator;
        this.externalNameValidator = externalNameValidator;
        this.externalBarcodeValidator = externalBarcodeValidator;
        this.visiumLpSlideBarcodeValidator = visiumLpSlideBarcodeValidator;
        this.tissueAdhesionBarcodeValidator = tissueAdhesionBarcodeValidator;
        this.xeniumBarcodeValidator = xeniumBarcodeValidator;
        this.replicateValidator = replicateValidator;
        this.slideLotValidator = slideLotValidator;
        this.thicknessSanitiser = thicknessSanitiser;
        this.sectionValidator = sectionValidator;
        this.blockFieldChecker = blockFieldChecker;
        this.slotRegionService = slotRegionService;
        this.workService = workService;
        this.bioRiskService = bioRiskService;
    }

    public RegisterValidation createBlockRegisterValidation(BlockRegisterRequest request) {
        return new BlockRegisterValidationImp(request, donorRepo, hmdmcRepo, ttRepo, ltRepo, mediumRepo,
                fixativeRepo, tissueRepo, speciesRepo, cellClassRepo, labwareRepo, donorNameValidator,
                externalNameValidator, replicateValidator, externalBarcodeValidator,
                blockFieldChecker, bioRiskService, workService);
    }

    public SectionRegisterValidation createSectionRegisterValidation(SectionRegisterRequest request) {
        return new SectionRegisterValidation(request, donorRepo, speciesRepo, ltRepo, labwareRepo,
                hmdmcRepo, ttRepo, fixativeRepo, cellClassRepo, mediumRepo, tissueRepo, bioStateRepo,
                slotRegionService, bioRiskService, workService,
                externalBarcodeValidator, donorNameValidator, externalNameValidator, replicateValidator,
                visiumLpSlideBarcodeValidator, xeniumBarcodeValidator, tissueAdhesionBarcodeValidator,
                slideLotValidator, sectionValidator,
                thicknessSanitiser);
    }
}
