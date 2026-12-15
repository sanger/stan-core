package uk.ac.sanger.sccp.stan.repo;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import uk.ac.sanger.sccp.stan.EntityCreator;
import uk.ac.sanger.sccp.stan.model.*;

import javax.transaction.Transactional;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static uk.ac.sanger.sccp.utils.BasicUtils.asList;

/**
 * Test {@link LabwareNoteRepo}
 * @author dr6
 */
@SpringBootTest
@ActiveProfiles(profiles = "test")
@Import(EntityCreator.class)
public class TestLabwareNoteRepo {
    @Autowired
    LabwareNoteRepo labwareNoteRepo;
    @Autowired
    OperationRepo opRepo;

    @Autowired
    EntityCreator entityCreator;

    @Test
    @Transactional
    public void testFindByOperationId() {
        OperationType opType = entityCreator.createOpType("Stir", null, OperationTypeFlag.IN_PLACE);
        OperationType opType2 = entityCreator.createOpType("Stir2", null, OperationTypeFlag.IN_PLACE);
        User user = entityCreator.createUser("user1");
        Integer op1id = opRepo.save(new Operation(null, opType, null, null, user)).getId();
        Integer op2id = opRepo.save(new Operation(null, opType, null, null, user)).getId();

        final LabwareType lt1 = entityCreator.createLabwareType("lt1", 1, 1);
        Labware lw = entityCreator.createLabware("STAN-A1", lt1);

        LabwareNote note1 = labwareNoteRepo.save(new LabwareNote(null, lw.getId(), op1id, "Alpha", "Beta"));
        LabwareNote note2 = labwareNoteRepo.save(new LabwareNote(null, lw.getId(), op1id, "Alpha", "Gamma"));
        LabwareNote note3 = labwareNoteRepo.save(new LabwareNote(null, lw.getId(), op1id, "Delta", "Gamma"));

        LabwareNote note4 = labwareNoteRepo.save(new LabwareNote(null, lw.getId(), op2id, "Epsilon", "Zeta"));

        assertThat(labwareNoteRepo.findAllByOperationIdIn(List.of(-1))).isEmpty();
        assertThat(labwareNoteRepo.findAllByOperationIdIn(List.of(op1id))).containsExactlyInAnyOrder(note1, note2, note3);
        assertThat(labwareNoteRepo.findAllByOperationIdIn(List.of(op2id))).containsExactly(note4);
        assertThat(labwareNoteRepo.findAllByOperationIdIn(List.of(op1id, op2id))).containsExactlyInAnyOrder(note1, note2, note3, note4);

        assertThat(labwareNoteRepo.findAllByNameAndLabwareIdInAndOperationType("Alpha", List.of(lw.getId()), opType))
                .containsExactlyInAnyOrder(note1, note2);
        assertThat(labwareNoteRepo.findAllByNameAndLabwareIdInAndOperationType("Alpha", List.of(lw.getId()), opType2))
                .isEmpty();
        assertThat(labwareNoteRepo.findAllByNameAndLabwareIdInAndOperationType("Alpha", List.of(-1), opType))
                .isEmpty();
    }

    @Test
    @Transactional
    public void testExistsByNameAndValue() {
        OperationType opType = entityCreator.createOpType("Stir", null, OperationTypeFlag.IN_PLACE);
        User user = entityCreator.createUser("user1");
        Integer op1id = opRepo.save(new Operation(null, opType, null, null, user)).getId();

        final LabwareType lt1 = entityCreator.createLabwareType("lt1", 1, 1);
        Integer lwId = entityCreator.createLabware("STAN-A1", lt1).getId();

        assertFalse(labwareNoteRepo.existsByNameAndValue("A", "Alpha"));
        labwareNoteRepo.save(new LabwareNote(null, lwId, op1id, "A", "Alpha"));
        assertFalse(labwareNoteRepo.existsByNameAndValue("A", "Beta"));
        assertFalse(labwareNoteRepo.existsByNameAndValue("B", "Alpha"));
        assertTrue(labwareNoteRepo.existsByNameAndValue("A", "Alpha"));
    }

    @Test
    @Transactional
    public void testFindAllByNameAndValueAndOperationType() {
        OperationType opType = entityCreator.createOpType("Stir", null, OperationTypeFlag.IN_PLACE);
        OperationType opType2 = entityCreator.createOpType("Shake", null, OperationTypeFlag.IN_PLACE);
        User user = entityCreator.createUser("user1");
        Integer op1id = opRepo.save(new Operation(null, opType, null, null, user)).getId();
        Integer op2id = opRepo.save(new Operation(null, opType2, null, null, user)).getId();
        LabwareType lt = entityCreator.getTubeType();
        Integer lwId = entityCreator.createLabware("STAN-1", lt).getId();
        Integer lw2Id = entityCreator.createLabware("STAN-2", lt).getId();

        List<LabwareNote> notes = asList(labwareNoteRepo.saveAll(List.of(
                new LabwareNote(null, lwId, op1id, "Alpha", "10"),
                new LabwareNote(null, lwId, op1id, "Alpha", "11"),
                new LabwareNote(null, lw2Id, op1id, "Beta", "10"),
                new LabwareNote(null, lw2Id, op2id, "Alpha", "10"),
                new LabwareNote(null, lw2Id, op1id, "Alpha", "10")
        )));
        assertThat(labwareNoteRepo.findAllByNameAndValueAndOperationType("Alpha", "10", opType))
                .containsExactlyInAnyOrder(notes.getFirst(), notes.getLast());
    }
}
