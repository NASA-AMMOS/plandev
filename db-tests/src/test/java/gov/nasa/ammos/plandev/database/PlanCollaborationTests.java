package gov.nasa.ammos.plandev.database;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import gov.nasa.ammos.plandev.database.types.Activity;

import static gov.nasa.ammos.plandev.database.types.Activity.assertActivityEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import gov.nasa.ammos.plandev.database.TagsTests.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@SuppressWarnings("SqlSourceToSinkFlow")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class PlanCollaborationTests {
  private DatabaseTestHelper helper;
  private MerlinDatabaseTestHelper merlinHelper;

  private Connection connection;
  int missionModelId;

  @BeforeEach
  void beforeEach() throws SQLException {
    missionModelId = merlinHelper.insertMissionModel(merlinHelper.insertFileUpload());
  }

  @AfterEach
  void afterEach() throws SQLException {
    helper.clearSchema("merlin");
  }

  @BeforeAll
  void beforeAll() throws SQLException, IOException, InterruptedException {
    helper = new DatabaseTestHelper("plan_collaboration_tests", "Plan Collaboration Tests");
    connection = helper.connection();
    merlinHelper = new MerlinDatabaseTestHelper(connection);
    merlinHelper.insertUser("PlanCollaborationTests");
    merlinHelper.insertUser("PlanCollaborationTests Reviewer");
    merlinHelper.insertUser("PlanCollaborationTests Requester");
  }

  @AfterAll
  void afterAll() throws SQLException, IOException, InterruptedException {
    helper.close();
  }

  //region Helper Methods
  private void updateActivityCreatedBy(String newCreator, int activityId, int planId) throws SQLException {
    try (final var statement = connection.createStatement()) {
      statement.execute(
          // language=sql
          """
          update merlin.activity_directive
          set created_by = '%s'
          where id = %d and plan_id = %d;
          """.formatted(newCreator, activityId, planId));
    }
  }

  private String getActivityCreatedBy(int activityId, int planId) throws SQLException {
    try (final var statement = connection.createStatement()) {
      final var res = statement.executeQuery(
          // language=sql
          """
          select created_by
          from merlin.activity_directive
          where id = %d and plan_id = %d;
          """.formatted(activityId, planId));
      res.next();
      return res.getString("created_by");
    }
  }

  private void updateActivityLastModifiedBy(String newModifier, int activityId, int planId) throws SQLException {
    try(final var statement = connection.createStatement()) {
      statement.execute(
          //language=sql
          """
          update merlin.activity_directive
          set last_modified_by = '%s'
          where id = %d and plan_id = %d;
          """.formatted(newModifier, activityId, planId));
    }
  }

  private String getActivityLastModifiedBy(int activityId, int planId) throws SQLException {
    try (final var statement = connection.createStatement()) {
      final var res = statement.executeQuery(
          // language=sql
          """
          select last_modified_by
          from merlin.activity_directive
          where id = %d and plan_id = %d;
          """.formatted(activityId, planId));
      res.next();
      return res.getString("last_modified_by");
    }
  }

  int duplicatePlan(final int planId, final String newPlanName) throws SQLException {
    try (final var statement = connection.createStatement()) {
      final var res = statement.executeQuery(
          //language=sql
          """
          select merlin.duplicate_plan(%s, '%s', 'PlanCollaborationTests') as id;
          """.formatted(planId, newPlanName));
      res.next();
      return res.getInt("id");
    }
  }

  int createSnapshot(final int planId) throws SQLException {
    try (final var statement = connection.createStatement()) {
      final var res = statement.executeQuery(
          //language=sql
          """
          select merlin.create_snapshot(%s) as id;
          """.formatted(planId));
      res.next();
      return res.getInt("id");
    }
  }

  int createSnapshot(final int planId, final String snapshot_name, final MerlinDatabaseTestHelper.User user) throws SQLException {
    try (final var statement = connection.createStatement()) {
      final var res = statement.executeQuery(
          //language=sql
          """
          select * from hasura.create_snapshot(%s, '%s', '%s'::json);
          """.formatted(planId, snapshot_name, user.session()));
      res.next();
      return res.getInt(1);
    }
  }

  void insertPlanLatestSnapshot(final int planId, final int snapshotId) throws SQLException {
    try(final var statement = connection.createStatement()){
      statement.execute(
          //language=sql
          """
          insert into merlin.plan_latest_snapshot(plan_id, snapshot_id) VALUES (%d, %d);
          """.formatted(planId, snapshotId));
    }
  }

  private int getLatestSnapshot(final int planId) throws SQLException {
    final var snapshots = getLatestSnapshots(planId);
    assertEquals(1, snapshots.size());
    return snapshots.get(0);
  }

  private List<Integer> getLatestSnapshots(final int planId) throws SQLException {
    try(final var statement = connection.createStatement()){
        final var results = statement.executeQuery(
            //language=sql
            """
            SELECT snapshot_id
            FROM merlin.plan_latest_snapshot
            WHERE plan_id = %d
            ORDER BY snapshot_id DESC
            """.formatted(planId)
        );
        final List<Integer> latestSnapshots = new ArrayList<>();
        while (results.next()) {
          latestSnapshots.add(results.getInt(1));
        }
        return latestSnapshots;
      }
  }

  private List<Integer> getPlanHistory(final int planId) throws SQLException{
    try (final var statement = connection.createStatement()) {
      final var res = statement.executeQuery(
          //language=sql
          """
          SELECT merlin.get_plan_history(%d);
          """.formatted(planId));
      final ArrayList<Integer> ancestorPlanIds = new ArrayList<>();
      while(res.next()) {
        ancestorPlanIds.add(res.getInt(1));
      }
      return ancestorPlanIds;
    }
  }

  private SnapshotMetadata getSnapshotMetadata(final int snapshotId) throws SQLException {
    try (final var statement = connection.createStatement()) {
      final var res = statement.executeQuery(
      //language=sql
      """
        SELECT *
        FROM merlin.plan_snapshot
        WHERE snapshot_id = %d;
      """.formatted(snapshotId));
      res.next();
      return new SnapshotMetadata(
          res.getInt("snapshot_id"),
          res.getInt("plan_id"),
          res.getInt("model_id"),
          res.getInt("revision"),
          res.getString("plan_start_time"),
          res.getString("plan_duration"),
          res.getString("snapshot_name"),
          res.getString("description"),
          res.getString("taken_by"),
          res.getString("taken_at")
      );
    }
  }

  void restoreFromSnapshot(final int planId, final int snapshotId) throws SQLException {
    try (final var statement = connection.createStatement()) {
      statement.execute(
        //language=sql
        """
        call merlin.restore_from_snapshot(%d, %d);
        """.formatted(planId, snapshotId));
    }
  }

  int getParentPlanId(final int planId) throws SQLException{
    try (final var statement = connection.createStatement()) {
      final var res = statement.executeQuery(
          //language=sql
          """
          select parent_id
          from merlin.plan p
          where p.id = %d;
          """.formatted(planId));
      res.next();
      return res.getInt("parent_id");
    }
  }

  private void lockPlan(final int planId) throws SQLException{
    try(final var statement = connection.createStatement()){
      statement.execute(
          //language=sql
          """
          update merlin.plan
          set is_locked = true
          where id = %d;
          """.formatted(planId));
    }
  }

  private void unlockPlan(final int planId) throws SQLException{
    //Unlock first to allow for after tasks
    try(final var statement = connection.createStatement()){
      statement.execute(
          //language=sql
          """
          update merlin.plan
          set is_locked = false
          where id = %d;
          """.formatted(planId));
    }
  }

  private boolean isPlanLocked(final int planId) throws SQLException {
    try (final var statement = connection.createStatement()) {
      final var res = statement.executeQuery(
          //language=sql
          """
          select is_locked
          from merlin.plan
          where id = %d;
          """.formatted(planId));
      assertTrue(res.next());
      return  res.getBoolean(1);
    }
  }

  int getMergeBaseFromPlanIds(final int planIdReceivingChanges, final int planIdSupplyingChanges) throws SQLException{
    try(final var statement = connection.createStatement()){
      final var snapshotIdSupplyingChanges = getLatestSnapshots(planIdSupplyingChanges).get(0);
      final var res = statement.executeQuery(
          //language=sql
          """
          select merlin.get_merge_base(%d, %d);
          """.formatted(planIdReceivingChanges, snapshotIdSupplyingChanges));

      res.next();
      return res.getInt(1);
    }
  }

  private int createMergeRequest(final int planId_receiving, final int planId_supplying) throws SQLException{
    try(final var statement = connection.createStatement()){
      final var res = statement.executeQuery(
          //language=sql
          """
          select merlin.create_merge_request(%d, %d, 'PlanCollaborationTests Requester');
          """.formatted(planId_supplying, planId_receiving)
      );
      res.next();
      return res.getInt(1);
    }
  }

  private void beginMerge(final int mergeRequestId) throws SQLException{
    try(final var statement = connection.createStatement()){
      statement.execute(
          //language=sql
          """
          call merlin.begin_merge(%d, 'PlanCollaborationTests Reviewer')
          """.formatted(mergeRequestId)
      );
    }
  }

  private void commitMerge(final int mergeRequestId) throws SQLException{
    try(final var statement = connection.createStatement()){
      statement.execute(
          //language=sql
          """
          call merlin.commit_merge(%d)
          """.formatted(mergeRequestId)
      );
    }
  }

  private void withdrawMergeRequest(final int mergeRequestId) throws SQLException{
    try(final var statement = connection.createStatement()){
      statement.execute(
          //language=sql
          """
          call merlin.withdraw_merge_request(%d)
          """.formatted(mergeRequestId)
      );
    }
  }

  private void denyMerge(final int mergeRequestId) throws SQLException{
    try(final var statement = connection.createStatement()){
      statement.execute(
          //language=sql
          """
          call merlin.deny_merge(%d)
          """.formatted(mergeRequestId)
      );
    }
  }

  private void cancelMerge(final int mergeRequestId) throws SQLException{
    try(final var statement = connection.createStatement()){
      statement.execute(
          //language=sql
          """
          call merlin.cancel_merge(%d)
          """.formatted(mergeRequestId)
      );
    }
  }

  private void setResolution(final int mergeRequestId, final int activityId, final String status) throws SQLException {
    try(final var statement = connection.createStatement()){
        statement.execute(
            //language=sql
            """
            update merlin.conflicting_activities
            set resolution = '%s'::merlin.conflict_resolution
            where merge_request_id = %d and activity_id = %d;
            """.formatted(status, mergeRequestId, activityId)
        );
    }
  }

  ArrayList<ConflictingActivity> getConflictingActivities(final int mergeRequestId) throws SQLException {
    final var conflicts = new ArrayList<ConflictingActivity>();
    try (final var statement = connection.createStatement()) {
      final var res = statement.executeQuery(
          //language=sql
          """
          select activity_id, change_type_supplying, change_type_receiving
          from merlin.conflicting_activities
          where merge_request_id = %d
          order by activity_id;
          """.formatted(mergeRequestId));
      while (res.next()) {
        conflicts.add(new ConflictingActivity(
            res.getInt("activity_id"),
            res.getString("change_type_supplying"),
            res.getString("change_type_receiving")
        ));
      }
    }
    return conflicts;
  }

  ArrayList<StagingAreaActivity> getStagingAreaActivities(final int mergeRequestId) throws SQLException{
    final var activities = new ArrayList<StagingAreaActivity>();
    try (final var statement = connection.createStatement()) {
      final var res = statement.executeQuery(
          //language=sql
          """
          select activity_id, change_type
          from merlin.merge_staging_area
          where merge_request_id = %d
          order by activity_id;
          """.formatted(mergeRequestId));
      while (res.next()) {
        activities.add(new StagingAreaActivity(
            res.getInt("activity_id"),
            res.getString("change_type")
        ));
      }
    }
    return activities;
  }

  private ArrayList<SnapshotActivity> getSnapshotActivities(final int snapshotId) throws SQLException {
    try (final var statement = connection.createStatement()) {
      final var res = statement.executeQuery(
          //language=sql
          """
          SELECT *
          FROM merlin.plan_snapshot_activities
          WHERE snapshot_id = %d
          ORDER BY id;
          """.formatted(snapshotId));

      final var activities = new ArrayList<SnapshotActivity>();
      while (res.next()){
        activities.add(new SnapshotActivity(
            res.getInt("id"),
            res.getInt("snapshot_id"),
            res.getString("name"),
            res.getInt("source_scheduling_goal_id"),
            res.getInt("source_scheduling_goal_invocation_id"),
            res.getString("created_at"),
            res.getString("created_by"),
            res.getString("last_modified_at"),
            res.getString("last_modified_by"),
            res.getString("start_offset"),
            res.getString("type"),
            res.getString("arguments"),
            res.getString("last_modified_arguments_at"),
            res.getString("metadata"),
            res.getString("anchor_id"),
            res.getBoolean("anchored_to_start")
        ));
      }
      return activities;
    }
  }

  private MergeRequest getMergeRequest(final int requestId) throws SQLException {
    try (final var statement = connection.createStatement()) {
      final var res = statement.executeQuery(
          //language=sql
          """
          SELECT *
          FROM merlin.merge_request
          WHERE id = %d;
          """.formatted(requestId));
      res.next();
      return new MergeRequest(
          res.getInt("id"),
          res.getInt("plan_id_receiving_changes"),
          res.getInt("snapshot_id_supplying_changes"),
          res.getInt("merge_base_snapshot_id"),
          res.getString("status")
      );
    }
  }

  private void setMergeRequestStatus(final int requestId, final String newStatus) throws SQLException {
    try(final var statement = connection.createStatement()) {
      statement.execute(
          //language=sql
          """
          UPDATE merlin.merge_request
          SET status = '%s'
          WHERE id = %d;
          """.formatted(newStatus, requestId)
      );
    }
  }

  private static void assertActivityEqualsSnapshot(final Activity expected, final SnapshotActivity actual) {
    // validate all shared properties
    assertEquals(expected.activityId(), actual.activityId());
    assertEquals(expected.name(), actual.name());
    assertEquals(expected.sourceSchedulingGoalId(), actual.sourceSchedulingGoalId());
    assertEquals(expected.sourceSchedulingGoalInvocationId(), actual.sourceSchedulingGoalInvocationId());
    assertEquals(expected.createdAt(), actual.createdAt());
    assertEquals(expected.createdBy(), actual.createdBy());
    assertEquals(expected.startOffset(), actual.startOffset());
    assertEquals(expected.type(), actual.type());
    assertEquals(expected.arguments(), actual.arguments());
    assertEquals(expected.metadata(), actual.metadata());
    assertEquals(expected.anchorId(), actual.anchorId());
    assertEquals(expected.anchoredToStart(), actual.anchoredToStart());
  }
  //endregion

  //region Records
  private record SnapshotMetadata(
      int snapshot_id,
      int plan_id,
      int model_id,
      int revision,
      String planStartTime,
      String planDuration,
      String snapshot_name,
      String description,
      String taken_by,
      String taken_at) {}
  private record SnapshotActivity(
      int activityId,
      int snapshotId,
      String name,
      int sourceSchedulingGoalId,
      int sourceSchedulingGoalInvocationId,
      String createdAt,
      String createdBy,
      String lastModifiedAt,
      String lastModifiedBy,
      String startOffset,
      String type,
      String arguments,
      String lastModifiedArgumentsAt,
      String metadata,
      String anchorId,  // Since anchor_id allows for null values, this is a String to avoid confusion over what the number means.
      boolean anchoredToStart
  ) {}
  record ConflictingActivity(int activityId, String changeTypeSupplying, String changeTypeReceiving) {}
  record StagingAreaActivity(int activityId, String changeType) {} //only relevant fields
  private record MergeRequest(int requestId, int receivingPlan, int supplyingSnapshot, int mergeBaseSnapshot, String status) {}
  //endregion

  @Nested
  class PlanSnapshotTests{
    @Test
    void snapshotCapturesAllActivities() throws SQLException {
      final var planId = merlinHelper.insertPlan(missionModelId);
      final int activityCount = 200;
      final var activityIds = new HashSet<>();
      for (var i = 0; i < activityCount; i++) {
        activityIds.add(merlinHelper.insertActivity(planId));
      }
      final var planActivities = merlinHelper.getActivities(planId);

      final var snapshotId = createSnapshot(planId);
      final var snapshotActivities = getSnapshotActivities(snapshotId);

      //assert the correct number of activities were copied
      assertFalse(planActivities.isEmpty());
      assertFalse(snapshotActivities.isEmpty());
      assertEquals(planActivities.size(), snapshotActivities.size());
      assertEquals(activityCount, planActivities.size());

      for (int i = 0; i < activityCount; ++i) {
        //assert that this activity exists
        assertTrue(activityIds.contains(planActivities.get(i).activityId()));
        assertTrue(activityIds.contains(snapshotActivities.get(i).activityId()));
        // validate all shared properties
        assertActivityEqualsSnapshot(planActivities.get(i), snapshotActivities.get(i));

        // validate "modifiedAt" columns
        assertEquals(planActivities.get(i).lastModifiedAt(), snapshotActivities.get(i).lastModifiedAt());
        assertEquals(planActivities.get(i).lastModifiedBy(), snapshotActivities.get(i).lastModifiedBy());
        assertEquals(planActivities.get(i).lastModifiedArgumentsAt(), snapshotActivities.get(i).lastModifiedArgumentsAt());

        activityIds.remove(planActivities.get(i).activityId());
      }
      assert activityIds.isEmpty();
    }

    @Test
    void snapshotInheritsAllLatestAsParents() throws SQLException{
      final int planId = merlinHelper.insertPlan(missionModelId);

      //take n snapshots, then insert them all into the latest table
      final int numberOfSnapshots = 4;
      final int[] snapshotIds = new int[numberOfSnapshots];
      for(int i = 0; i < numberOfSnapshots; ++i){
        snapshotIds[i] = createSnapshot(planId);
      }

      //assert that there is exactly one entry for this plan in plan_latest_snapshot
      getLatestSnapshot(planId);
      try(final var statement = connection.createStatement()) {
        //delete the current entry of plan_latest_snapshot for this plan to avoid any confusion when it is readded below
        statement.execute(
            //language=sql
            """
            delete from merlin.plan_latest_snapshot where plan_id = %d;
            """.formatted(planId));
      }

      for (final int snapshotId : snapshotIds) {
        insertPlanLatestSnapshot(planId, snapshotId);
      }

      final int finalSnapshotId = createSnapshot(planId);

      //assert that there is now only one entry for this plan in plan_latest_snapshot
      getLatestSnapshot(planId);

      final var snapshotHistory = new ArrayList<Integer>();
      try(final var statement = connection.createStatement()) {
        final var res = statement.executeQuery(
            //language=sql
            """
            select merlin.get_snapshot_history(%d);
            """.formatted(finalSnapshotId));

        while (res.next()) {
          snapshotHistory.add(res.getInt(1));
        }
      }

      //assert that the snapshot history is n+1 long
      assertEquals(numberOfSnapshots + 1, snapshotHistory.size());

      //assert that res contains, in order: finalSnapshotId, snapshotId[0,1,...,n]
      assertEquals(finalSnapshotId, snapshotHistory.get(0));

      for (var i = 1; i < snapshotHistory.size(); i++) {
        assertEquals(snapshotIds[i - 1], snapshotHistory.get(i));
      }
    }

    @Test
    void snapshotFailsForNonexistentPlanId() {
      final var ex = assertThrows(SQLException.class, () -> createSnapshot(1000));
      assertTrue(ex.getMessage().contains("Plan 1000 does not exist."));
    }

    @Test
    void createNamedSnapshot() throws SQLException {
      final var planId = merlinHelper.insertPlan(missionModelId);
      final SnapshotMetadata snapshot = getSnapshotMetadata(createSnapshot(planId, "Snapshot", merlinHelper.admin));
      assertEquals(merlinHelper.admin.name(), snapshot.taken_by);
      assertEquals("Snapshot", snapshot.snapshot_name);
      assertEquals(planId, snapshot.plan_id);
      assertEquals(0, snapshot.revision);
    }

    /**
     * Snapshots can have duplicate names, as they have a description field to help
     * disambiguate them
     */
    @Test
    void namedSnapshotsMayHaveDuplicateNames() throws SQLException{
      final var planId = merlinHelper.insertPlan(missionModelId);
      createSnapshot(planId, "Snapshot", merlinHelper.admin);
      assertDoesNotThrow(() -> createSnapshot(planId, "Snapshot", merlinHelper.admin));
    }

    @Test
    void canCreateMultipleNamedSnapshots() throws SQLException{
      final var planId = merlinHelper.insertPlan(missionModelId, merlinHelper.user.name());
      final var firstSnapshotId = createSnapshot(planId, "First Snapshot", merlinHelper.admin);
      final var secondSnapshotId = createSnapshot(planId, "Second Snapshot", merlinHelper.user);
      final var firstSnapshot = getSnapshotMetadata(firstSnapshotId);
      final var secondSnapshot = getSnapshotMetadata(secondSnapshotId);

      assertEquals(firstSnapshotId, firstSnapshot.snapshot_id);
      assertEquals(secondSnapshotId, secondSnapshot.snapshot_id);
      assertNotEquals(firstSnapshotId, secondSnapshotId);

      assertEquals("First Snapshot", firstSnapshot.snapshot_name);
      assertEquals("Second Snapshot", secondSnapshot.snapshot_name);

      assertEquals(merlinHelper.admin.name(), firstSnapshot.taken_by);
      assertEquals(merlinHelper.user.name(), secondSnapshot.taken_by);
    }

    /**
     * A snapshot is automatically taken when the plan bounds are updated.
     */
    @Test
    void snapshotTakenOnPlanBoundsUpdate() throws SQLException {
      final var planId = merlinHelper.insertPlan(missionModelId, merlinHelper.user.name());
      assertTrue(getLatestSnapshots(planId).isEmpty());

      // Update plan bounds
      merlinHelper.updatePlanDuration(planId, "28:00:00");

      final var latestSnapshots = getLatestSnapshots(planId);
      assertEquals(1, latestSnapshots.size());

      // Check the snapshot's contents
      final var snapshot = getSnapshotMetadata(latestSnapshots.getFirst());
      assertEquals("Plan Bound Adjustment", snapshot.snapshot_name);
      assertEquals("Automatic snapshot made before adjusting plan bounds from "
                   + "[2020-01-01 00:00:00+00 - 2020-01-01 00:00:00+00] to "
                   + "[2020-01-01 00:00:00+00 - 2020-01-02 04:00:00+00]", snapshot.description);
      assertEquals(planId, snapshot.plan_id);
      assertEquals(missionModelId, snapshot.model_id);
      assertEquals("2020-01-01 00:00:00+00", snapshot.planStartTime);
      assertEquals("00:00:00", snapshot.planDuration);

      // Assert that the snapshot was taken BEFORE the plan's revision was updated
      assertEquals(0, snapshot.revision);
      assertTrue(merlinHelper.getPlanRevision(planId) > 0);
    }
  }

  @Nested
  class RestorePlanSnapshotTests{
    @Test
    void restoreFailsForNonexistentPlan() throws SQLException {
      final int snapshotId = createSnapshot(merlinHelper.insertPlan(missionModelId));
      final var ex = assertThrows(SQLException.class, () -> restoreFromSnapshot(-1, snapshotId));
      assertTrue(ex.getMessage().contains("Cannot Restore: Plan with ID -1 does not exist."));
    }

    @Test
    void restoreFailsForNonexistentSnapshot() throws SQLException {
      final int planId = merlinHelper.insertPlan(missionModelId);
      final var ex = assertThrows(SQLException.class, () -> restoreFromSnapshot(planId, -1));
      assertTrue(ex.getMessage().contains("Cannot Restore: Snapshot with ID -1 does not exist."));
    }

    @Test
    void cannotRestoreSnapshotOfDifferentPlan() throws SQLException {
      final int wrongPlan = merlinHelper.insertPlan(missionModelId);
      final int snapshotId = createSnapshot(wrongPlan);
      final int planId = merlinHelper.insertPlan(missionModelId, merlinHelper.user.name(), "Other Plan");

      final var ex = assertThrows(SQLException.class, () -> restoreFromSnapshot(planId, snapshotId));
      assertTrue(ex.getMessage().contains("Cannot Restore: Snapshot %d is not a snapshot of Plan 'Other Plan' (ID %d)"
                                                .formatted(snapshotId, planId)));
    }

    @Test
    void cannotRestoreBranchToParentSnapshot() throws SQLException {
      final int wrongPlan = merlinHelper.insertPlan(missionModelId);
      final int snapshotId = createSnapshot(wrongPlan);
      final int branchId = duplicatePlan(wrongPlan, "Different Plan");

      final var ex = assertThrows(SQLException.class, () -> restoreFromSnapshot(branchId, snapshotId));
      assertTrue(ex.getMessage().contains("Cannot Restore: Snapshot %d is not a snapshot of Plan 'Different Plan' (ID %d)"
                                                .formatted(snapshotId, branchId)));
    }

    @Test
    void restoresDeletedActivities() throws SQLException {
      final int planId = merlinHelper.insertPlan(missionModelId);
      final Activity deletedDirective = merlinHelper.getActivity(planId, merlinHelper.insertActivity(planId));
      final int snapshotId =  createSnapshot(planId);

      // Empty Plan
      merlinHelper.deleteActivityDirective(planId, deletedDirective.activityId());
      assertEquals(0, merlinHelper.getActivities(planId).size());

      // Restore Plan from Snapshot
      restoreFromSnapshot(planId, snapshotId);
      final var planActivities = merlinHelper.getActivities(planId);
      assertEquals(1, planActivities.size());

      // Assert that restored directive equals what it did before (aside from last_updated fields)
      final Activity restoredDirective = planActivities.get(0);
      assertActivityEquals(deletedDirective, restoredDirective);
    }

    @Test
    void restoreDeletesAddedActivities() throws SQLException {
      final int planId = merlinHelper.insertPlan(missionModelId);
      final Activity stableDirective = merlinHelper.getActivity(planId, merlinHelper.insertActivity(planId));
      final int snapshotId =  createSnapshot(planId);

      // Add new Directive
      merlinHelper.insertActivity(planId);
      assertEquals(2, merlinHelper.getActivities(planId).size());

      // Restore Plan from Snapshot
      restoreFromSnapshot(planId, snapshotId);
      final var planActivities = merlinHelper.getActivities(planId);
      assertEquals(1, planActivities.size());

      // Assert that remaining directive is the one that was there at the time of the snapshot
      final Activity restoredDirective = planActivities.get(0);
      assertActivityEquals(stableDirective, restoredDirective);
    }

    @Test
    void restoresChangedActivities() throws SQLException {
      final int planId = merlinHelper.insertPlan(missionModelId);
      final int oldDirectiveId = merlinHelper.insertActivity(planId);
      merlinHelper.updateActivityName("old name", oldDirectiveId, planId);
      final Activity oldDirective = merlinHelper.getActivity(planId, oldDirectiveId);
      final int snapshotId =  createSnapshot(planId);

      // Modify Directive
      merlinHelper.updateActivityName("new name", oldDirective.activityId(), planId);

      // Restore Plan from Snapshot
      restoreFromSnapshot(planId, snapshotId);
      final var planActivities = merlinHelper.getActivities(planId);
      assertEquals(1, planActivities.size());

      // Assert that directive's state has been restored
      final Activity restoredDirective = planActivities.get(0);
      assertActivityEquals(oldDirective, restoredDirective);
    }

    /**
     * If plan bounds are updated after a snapshot is taken, then restoring the snapshot
     * restores the boundaries to those at the time of the snapshot.
     */
    @Test
    void restoresPlanBounds() throws SQLException {
      // Create a plan with an activity
      final var planId = merlinHelper.insertPlan(missionModelId, merlinHelper.user.name());
      final var activity = merlinHelper.getActivity(planId, merlinHelper.insertActivity(planId, "10:00:00"));

      // Update plan bounds
      merlinHelper.updatePlanBounds(planId, "2026-01-01T00:00:00", "28:00:00");
      // Verify the activity has had its start offset updated
      assertNotEquals(activity.startOffset(), activity.refresh(merlinHelper).startOffset());

      // Get a handle on the revision
      final var oldRevision = merlinHelper.getPlanRevision(planId);

      // Add an activity
      // This activity checks that restoring a snapshot that changes plan bounds
      // doesn't attempt to update the anchor validations of activities that are removed
      // by the snapshot restoration process
      merlinHelper.insertActivity(planId);

      // Restore the automatically created snapshot
      final var oldSnapshotId = getLatestSnapshot(planId);
      restoreFromSnapshot(planId, oldSnapshotId);

      // The plan bounds should be restored
      assertEquals("2020-01-01 00:00:00+00", merlinHelper.getPlanStartTime(planId));
      assertEquals("00:00:00", merlinHelper.getPlanDuration(planId));

      // The plan's revision should have been updated
      assertTrue(merlinHelper.getPlanRevision(planId) > oldRevision);

      // The added activity should be gone, and the original activity should be restored to its initial state
      final var planActivities = merlinHelper.getActivities(planId);
      assertEquals(1, planActivities.size());
      Activity.assertActivityEquals(activity, planActivities.getFirst());

      // A new snapshot should have been created
      final var newSnapshotId = getLatestSnapshot(planId);
      assertNotEquals(oldSnapshotId, newSnapshotId);

      // Check the new snapshot's contents
      final var snapshot = getSnapshotMetadata(newSnapshotId);
      assertEquals("Plan Bound Adjustment", snapshot.snapshot_name);
      assertEquals("Automatic snapshot made before adjusting plan bounds from "
                   + "[2026-01-01 00:00:00+00 - 2026-01-02 04:00:00+00] to "
                   + "[2020-01-01 00:00:00+00 - 2020-01-01 00:00:00+00]", snapshot.description);
      assertEquals(planId, snapshot.plan_id);
      assertEquals(missionModelId, snapshot.model_id);
      assertEquals("2026-01-01 00:00:00+00", snapshot.planStartTime);
      assertEquals("28:00:00", snapshot.planDuration);
    }
  }

  @Nested
  class DuplicatePlanTests{
    @Test
    void duplicateCapturesAllActivities() throws SQLException {
      /*
      TODO when we implement copying affiliated data
          (scheduling spec, constraints, command expansions...?),
          check that affiliated data has been copied as well
      */
      final var planId = merlinHelper.insertPlan(missionModelId);
      final int activityCount = 200;
      final var activityIds = new HashSet<>();
      for (var i = 0; i < activityCount; i++) {
        activityIds.add(merlinHelper.insertActivity(planId));
      }

      final var planActivities = merlinHelper.getActivities(planId);

      final var childPlan = duplicatePlan(planId, "My new duplicated plan");
      final var childActivities = merlinHelper.getActivities(childPlan);
      //assert the correct number of activities were copied
      assertFalse(planActivities.isEmpty());
      assertFalse(childActivities.isEmpty());
      assertEquals(planActivities.size(), childActivities.size());
      assertEquals(activityCount, planActivities.size());

      for (int i = 0; i < activityCount; ++i) {
        //assert that this activity exists
        assertTrue(activityIds.contains(planActivities.get(i).activityId()));
        assertTrue(activityIds.contains(childActivities.get(i).activityId()));
        // validate all shared properties
        assertActivityEquals(planActivities.get(i), childActivities.get(i));

        // validate "modified columns
        assertEquals(planActivities.get(i).lastModifiedAt(), childActivities.get(i).lastModifiedAt());
        assertEquals(planActivities.get(i).lastModifiedArgumentsAt(), childActivities.get(i).lastModifiedArgumentsAt());

        activityIds.remove(planActivities.get(i).activityId());
      }
      assert activityIds.isEmpty();
    }

    @Test
    void duplicateSetsLatestSnapshot() throws SQLException{
      final int parentPlanId = merlinHelper.insertPlan(missionModelId);
      final int parentOldSnapshot = createSnapshot(parentPlanId);
      final int childPlanId = duplicatePlan(parentPlanId, "Child Plan");

      // There should only be 1 latest snapshot
      final int parentLatestSnapshot = getLatestSnapshot(parentPlanId);
      final int childLatestSnapshot = getLatestSnapshot(childPlanId);

      assertEquals(childLatestSnapshot, parentLatestSnapshot);
      assertNotEquals(parentOldSnapshot, parentLatestSnapshot);
    }

    @Test
    void duplicateAttachesParentHistoryToChild() throws SQLException{
      final int parentPlanId = merlinHelper.insertPlan(missionModelId);
      final int numberOfSnapshots = 4;
      for(int i = 0; i < numberOfSnapshots; ++i){
        createSnapshot(parentPlanId);
      }
      final int childPlanId = duplicatePlan(parentPlanId, "Snapshot Inheritance Test");

      try(final var statementParent = connection.createStatement();
          final var statementChild = connection.createStatement()) {
        final var parentRes = statementParent.executeQuery(
            //language=sql
            """
            select merlin.get_snapshot_history_from_plan(%d);
            """.formatted(parentPlanId));
        final var childRes = statementChild.executeQuery(
            //language=sql
            """
            select merlin.get_snapshot_history_from_plan(%d);
            """.formatted(childPlanId));

        final var parentHistory = new ArrayList<Integer>();
        while (parentRes.next()) {
          parentHistory.add(parentRes.getInt(1));
        }

        assertEquals(numberOfSnapshots + 1, parentHistory.size());

        final var childHistory = new ArrayList<Integer>();
        while (childRes.next()) {
          childHistory.add(childRes.getInt(1));
        }

        assertEquals(parentHistory, childHistory);
      }
    }

    @Test
    void duplicateNonexistentPlanFails() {
      final var ex = assertThrows(SQLException.class, () -> duplicatePlan(1000, "Nonexistent Parent Duplicate"));
      assertTrue(ex.getMessage().contains("Plan 1000 does not exist."));
    }
  }

  @Nested
  class PlanHistoryTests {
    @Test
    void getPlanHistoryCapturesAllAncestors() throws SQLException {
      final int[] plans = new int[10];
      plans[0] = merlinHelper.insertPlan(missionModelId);
      for(int i = 1; i < plans.length; ++i){
        plans[i] = duplicatePlan(plans[i-1], "Child of "+(i-1));
      }

      final var history = getPlanHistory(plans[9]);
      for(int i = plans.length-1; i >= 0; --i) {
          assertEquals(plans[i], history.get(plans.length-1-i));
      }
    }

    @Test
    void getPlanHistoryNoAncestors() throws SQLException {
      final int planId = merlinHelper.insertPlan(missionModelId);

      //The history of a plan with no ancestors is itself.
      final var history = getPlanHistory(planId);
      assertEquals(1, history.size());
      assertEquals(planId, history.get(0));
    }

    @Test
    void getPlanHistoryInvalidId() {
      final var ex = assertThrows(SQLException.class, () -> getPlanHistory(-1));
      assertTrue(ex.getMessage().contains("Plan ID -1 is not present in plan table."));
    }

    @Test
    void grandparentAdoptsChildrenOnDelete() throws SQLException{
      final int grandparentPlan = merlinHelper.insertPlan(missionModelId);
      final int parentPlan = duplicatePlan(grandparentPlan, "Parent Plan");
      final int sibling1 = duplicatePlan(parentPlan, "Older Sibling");
      final int sibling2 = duplicatePlan(parentPlan, "Younger Sibling");
      final int childOfSibling1 = duplicatePlan(sibling1, "Child of Older Sibling");
      final int unrelatedPlan = merlinHelper.insertPlan(missionModelId);
      final int childOfUnrelatedPlan = duplicatePlan(unrelatedPlan, "Child of Related Plan");

      // Assert that parentage starts as expected
      assertEquals(0, getParentPlanId(grandparentPlan)); // When the value is null, res.getInt returns 0
      assertEquals(grandparentPlan, getParentPlanId(parentPlan));
      assertEquals(parentPlan, getParentPlanId(sibling1));
      assertEquals(parentPlan, getParentPlanId(sibling2));
      assertEquals(sibling1, getParentPlanId(childOfSibling1));
      assertEquals(0, getParentPlanId(unrelatedPlan));
      assertEquals(unrelatedPlan, getParentPlanId(childOfUnrelatedPlan));

      // Delete Parent Plan
      merlinHelper.deletePlan(parentPlan);

      // Assert that sibling1 and sibling2 now have grandparentPlan set as their parent
      assertEquals(0, getParentPlanId(grandparentPlan));
      assertEquals(grandparentPlan, getParentPlanId(sibling1));
      assertEquals(grandparentPlan, getParentPlanId(sibling2));
      assertEquals(sibling1, getParentPlanId(childOfSibling1));
      assertEquals(0, getParentPlanId(unrelatedPlan));
      assertEquals(unrelatedPlan, getParentPlanId(childOfUnrelatedPlan));
    }
  }

  @Nested
  class LockedPlanTests {
    @Test
    void updateActivityShouldFailOnLockedPlan() throws SQLException {
      final int planId = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(planId);
      final String newName = "Test :-)";
      final String oldName = "oldName";

      merlinHelper.updateActivityName(oldName, activityId, planId);

      try {
        lockPlan(planId);
        final var ex = assertThrows(SQLException.class, () -> merlinHelper.updateActivityName(newName, activityId, planId));
        assertTrue(ex.getMessage().contains("Plan " + planId + " is locked."));
      } finally {
        unlockPlan(planId);
      }

      //Assert that there is one activity and it is the one that was added earlier.
      final var activitiesBefore = merlinHelper.getActivities(planId);
      assertEquals(1, activitiesBefore.size());
      assertEquals(activityId, activitiesBefore.get(0).activityId());
      assertEquals(oldName, activitiesBefore.get(0).name());

      merlinHelper.updateActivityName(newName, activityId, planId);
      final var activitiesAfter = merlinHelper.getActivities(planId);
      assertEquals(1, activitiesAfter.size());
      assertEquals(activityId, activitiesAfter.get(0).activityId());
      assertEquals(newName, activitiesAfter.get(0).name());
    }

    @Test
    void deleteActivityShouldFailOnLockedPlan() throws SQLException {
      final var planId = merlinHelper.insertPlan(missionModelId);
      final var activityId = merlinHelper.insertActivity(planId);

      try {
        lockPlan(planId);
        final var ex = assertThrows(SQLException.class, () -> merlinHelper.deleteActivityDirective(planId, activityId));
        assertTrue(ex.getMessage().contains("Plan " + planId + " is locked."));
      } finally {
        unlockPlan(planId);
      }

      //Assert that there is one activity and it is the one that was added earlier.
      final var activitiesBefore = merlinHelper.getActivities(planId);
      assertEquals(1, activitiesBefore.size());
      assertEquals(activityId, activitiesBefore.get(0).activityId());

      merlinHelper.deleteActivityDirective(planId, activityId);
      final var activitiesAfter = merlinHelper.getActivities(planId);
      assertTrue(activitiesAfter.isEmpty());
    }

    @Test
    void insertActivityShouldFailOnLockedPlan() throws SQLException {
      final var planId = merlinHelper.insertPlan(missionModelId);

      try {
        lockPlan(planId);
        final var ex = assertThrows(SQLException.class, () -> merlinHelper.insertActivity(planId));
        assertTrue(ex.getMessage().contains("Plan " + planId + " is locked."));
      } finally {
        unlockPlan(planId);
      }

      //Assert that there are no activities for this plan.
      final var activitiesBefore = merlinHelper.getActivities(planId);
      assertTrue(activitiesBefore.isEmpty());

      final int insertedId = merlinHelper.insertActivity(planId);

      final var activitiesAfter = merlinHelper.getActivities(planId);
      assertEquals(1, activitiesAfter.size());
      assertEquals(insertedId, activitiesAfter.get(0).activityId());
    }

    @Test
    void changingPlanBoundsFailsOnLockedPlan() throws SQLException {
      final var planId = merlinHelper.insertPlan(
          missionModelId,
          merlinHelper.user.name(),
          "Bounds Locked Test",
          "2026-01-01T00:00:00+00",
          "24:00:00");

      try {
        lockPlan(planId);
        // Attempt to change start time
        final var exStartTime = assertThrows(SQLException.class, () -> merlinHelper.updatePlanStartTime(planId, "2025-01-01T00:00:00+00"));
        assertTrue(exStartTime.getMessage().contains("Plan " + planId + " is locked."));
        // Attempt to change end time
        final var exDuration = assertThrows(SQLException.class, () -> merlinHelper.updatePlanDuration(planId, "01:00:00"));
        assertTrue(exDuration.getMessage().contains("Plan " + planId + " is locked."));
      } finally {
        unlockPlan(planId);
      }

      // Assert the plan bounds are the same
      assertEquals("2026-01-01 00:00:00+00", merlinHelper.getPlanStartTime(planId));
      assertEquals("24:00:00", merlinHelper.getPlanDuration(planId));
    }

    @Test
    void beginReviewFailsOnLockedPlan() throws SQLException {
      final var planId = merlinHelper.insertPlan(missionModelId);
      merlinHelper.insertActivity(planId);
      final var childPlanId = duplicatePlan(planId, "Child Plan");

      final int mergeRequest = createMergeRequest(planId, childPlanId);

      try {
        lockPlan(planId);
        final var ex = assertThrows(SQLException.class, () -> beginMerge(mergeRequest));
        assertTrue(ex.getMessage().contains("Cannot begin merge request. Plan to receive changes is locked."));
      } finally {
        unlockPlan(planId);
      }
    }

    @Test
    void deletePlanFailsWhileLocked() throws SQLException {
      final var planId = merlinHelper.insertPlan(missionModelId);

      try {
        lockPlan(planId);
        final var ex = assertThrows(SQLException.class, () -> merlinHelper.deletePlan(planId));
        assertTrue(ex.getMessage().contains("Cannot delete locked plan."));
      } finally {
        unlockPlan(planId);
      }
    }

    /**
     * Assert that locking one plan does not stop other plans from being updated
     */
    @Test
    void lockingPlanDoesNotAffectOtherPlans() throws SQLException {
      final int planId = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(planId);
      final int relatedPlanId = duplicatePlan(planId, "Child");

      final int unrelatedPlanId = merlinHelper.insertPlan(missionModelId);
      final int unrelatedActivityId = merlinHelper.insertActivity(unrelatedPlanId);

      try {
        lockPlan(planId);

        //Update the activity in the unlocked plans
        final String newName = "Test";

        merlinHelper.updateActivityName(newName, activityId, relatedPlanId);
        merlinHelper.updateActivityName(newName, unrelatedActivityId, unrelatedPlanId);

        var relatedActivities = merlinHelper.getActivities(relatedPlanId);
        var unrelatedActivities = merlinHelper.getActivities(unrelatedPlanId);

        assertEquals(1, relatedActivities.size());
        assertEquals(1, unrelatedActivities.size());
        assertEquals(activityId, relatedActivities.get(0).activityId());
        assertEquals(unrelatedActivityId, unrelatedActivities.get(0).activityId());
        assertEquals(newName, relatedActivities.get(0).name());
        assertEquals(newName, unrelatedActivities.get(0).name());


        //Insert a new activity into the unlocked plans
        final int newActivityRelated = merlinHelper.insertActivity(relatedPlanId);
        final int newActivityUnrelated = merlinHelper.insertActivity(unrelatedPlanId);

        relatedActivities = merlinHelper.getActivities(relatedPlanId);
        unrelatedActivities = merlinHelper.getActivities(unrelatedPlanId);

        assertEquals(2, relatedActivities.size());
        assertEquals(2, unrelatedActivities.size());
        assertEquals(activityId, relatedActivities.get(0).activityId());
        assertEquals(unrelatedActivityId, unrelatedActivities.get(0).activityId());
        assertEquals(newActivityRelated, relatedActivities.get(1).activityId());
        assertEquals(newActivityUnrelated, unrelatedActivities.get(1).activityId());

        //Delete the first activity in the unlocked plans
        merlinHelper.deleteActivityDirective(relatedPlanId, activityId);
        merlinHelper.deleteActivityDirective(unrelatedPlanId, unrelatedActivityId);

        relatedActivities = merlinHelper.getActivities(relatedPlanId);
        unrelatedActivities = merlinHelper.getActivities(unrelatedPlanId);

        assertEquals(1, relatedActivities.size());
        assertEquals(1, unrelatedActivities.size());
        assertEquals(newActivityRelated, relatedActivities.get(0).activityId());
        assertEquals(newActivityUnrelated, unrelatedActivities.get(0).activityId());
      } finally {
        unlockPlan(planId);
      }

    }
  }

  @Nested
  class MergeBaseTests{
    /**
     * The MB between a plan and itself is its latest snapshot.
     * Create additional snapshots between creation and MB to verify this.
     */
    @Test
    void mergeBaseBetweenSelf() throws SQLException {
      final int parentPlanId = merlinHelper.insertPlan(missionModelId);
      final int planId = duplicatePlan(parentPlanId, "New Plan");

      createSnapshot(planId);
      createSnapshot(planId);
      final int mostRecentSnapshotId = createSnapshot(planId);

      assertEquals(mostRecentSnapshotId, getMergeBaseFromPlanIds(planId,planId));
    }

    /**
     * The MB between a plan and its child (and a child and its parent) is the creation snapshot for the child.
     * Create additional snapshots between creation and MB to verify this.
     */
    @Test
    void mergeBaseParentChild() throws SQLException {
      final int parentPlanId = merlinHelper.insertPlan(missionModelId);
      final int childPlanId = duplicatePlan(parentPlanId, "New Plan");
      final int childCreationSnapshotId = getLatestSnapshot(childPlanId);

      createSnapshot(childPlanId);
      createSnapshot(childPlanId);

      final int mergeBaseParentChild = getMergeBaseFromPlanIds(parentPlanId, childPlanId);
      final int mergeBaseChildParent = getMergeBaseFromPlanIds(childPlanId, parentPlanId);

      assertEquals(mergeBaseParentChild, mergeBaseChildParent);
      assertEquals(childCreationSnapshotId, mergeBaseParentChild);
    }

    /**
     * The MB between two sibling plans is the creation snapshot for the older sibling
     */
    @Test
    void mergeBaseSiblings() throws SQLException {
      final int parentPlan = merlinHelper.insertPlan(missionModelId);
      final int olderSibling = duplicatePlan(parentPlan, "Older");
      final int olderSibCreationId = getLatestSnapshot(olderSibling);

      final int youngerSibling = duplicatePlan(parentPlan, "Younger");

      final int mbOlderYounger = getMergeBaseFromPlanIds(olderSibling,youngerSibling);
      final int mbYoungerOlder = getMergeBaseFromPlanIds(youngerSibling, olderSibling);

      assertEquals(mbOlderYounger, mbYoungerOlder);
      assertEquals(olderSibCreationId, mbOlderYounger);
    }


    /**
     * The MB between a plan and its nth child is the creation snapshot of the child plan's n-1's ancestor.
     */
    @Test
    void mergeBase10thGrandchild() throws SQLException {
      final int ancestor = merlinHelper.insertPlan(missionModelId);
      int priorAncestor = duplicatePlan(ancestor, "Child of " + ancestor);

      final int ninthGrandparentCreation = getLatestSnapshot(priorAncestor);

      for (int i = 0; i < 8; ++i) {
        priorAncestor = duplicatePlan(priorAncestor, "Child of " + priorAncestor);
      }
      final int tenthGrandchild = duplicatePlan(priorAncestor, "10th Grandchild");

      final int mbAncestorGrandchild = getMergeBaseFromPlanIds(ancestor, tenthGrandchild);
      final int mbGrandchildAncestor = getMergeBaseFromPlanIds(tenthGrandchild, ancestor);

      assertEquals(mbGrandchildAncestor, mbAncestorGrandchild);
      assertEquals(ninthGrandparentCreation, mbAncestorGrandchild);
    }

    /**
     * The MB between nth-cousins is the creation snapshot of the eldest of the n-1 ancestors.
     */
    @Test
    void mergeBase10thCousin() throws SQLException{
      final int commonAncestor = merlinHelper.insertPlan(missionModelId);
      final int olderSibling = duplicatePlan(commonAncestor, "Older Sibling");
      final int olderSiblingCreation = getLatestSnapshot(olderSibling);
      final int youngerSibling = duplicatePlan(commonAncestor, "Younger Sibling");

      int olderDescendant = olderSibling;
      int youngerDescendant = youngerSibling;

      for (int i = 0; i < 9; ++i) {
        olderDescendant = duplicatePlan(olderDescendant, "Child of " + olderDescendant);
        youngerDescendant = duplicatePlan(youngerDescendant, "Child of " + youngerDescendant);
      }

      final int olderTenthCousin = duplicatePlan(olderDescendant, "Child of " + olderDescendant);
      final int youngerTenthCousin = duplicatePlan(youngerDescendant, "Child of " + youngerDescendant);

      final int mbOlderYounger = getMergeBaseFromPlanIds(olderTenthCousin, youngerTenthCousin);
      final int mbYoungerOlder = getMergeBaseFromPlanIds(youngerTenthCousin, olderTenthCousin);
      assertEquals(mbOlderYounger, mbYoungerOlder);
      assertEquals(olderSiblingCreation, mbOlderYounger);
    }

    /**
     * The MB between two plans that have been previously merged is the snapshot created during a merge
     */
    @Test
    void mergeBasePreviouslyMerged() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int newPlan = duplicatePlan(basePlan, "New Plan");
      final int creationSnapshot = getLatestSnapshot(newPlan);
      final int postMergeSnapshot;

      merlinHelper.insertActivity(newPlan);

      final int mergeRequest = createMergeRequest(basePlan, newPlan);
      beginMerge(mergeRequest);
      commitMerge(mergeRequest);

      try (final var statement = connection.createStatement()) {
        final var results = statement.executeQuery(
            //language=sql
            """
            SELECT snapshot_id_supplying_changes
            FROM merlin.merge_request mr
            WHERE mr.id = %d;
            """.formatted(mergeRequest)
        );
        assertTrue(results.next());
        postMergeSnapshot = results.getInt(1);
      }

      final int newMergeBase = getMergeBaseFromPlanIds(basePlan, newPlan);
      assertNotEquals(creationSnapshot, newMergeBase);
      assertEquals(postMergeSnapshot, newMergeBase);
    }

    /**
     * First, check that find_MB throws an error if the first ID is invalid.
     * Then, check that find_MB throws an error if the second ID is invalid.
     * As a side effect validates invalid IDs for get_snapshot_history_from_plan and get_snapshot_history
     */
    @Test
    void mergeBaseFailsForInvalidPlanIds() throws SQLException {
      final int planId = merlinHelper.insertPlan(missionModelId);
      final int snapshotId = createSnapshot(planId);

      try(final var statement = connection.createStatement()) {
        final var ex = assertThrows(SQLException.class, () -> statement.executeQuery(
            //language=sql
            """
            select merlin.get_merge_base(%d, -1);
            """.formatted(planId)));
        assertTrue(ex.getMessage().contains("Snapshot ID "+ -1 +" is not present in plan_snapshot table."));
      }

      try(final var statement = connection.createStatement()) {
        final var ex = assertThrows(SQLException.class, () -> statement.executeQuery(
            //language=sql
            """
            select merlin.get_merge_base(-2, %d);
            """.formatted(snapshotId)));
        assertTrue(ex.getMessage().contains("Plan with ID "+ -2 +" does not exist."));
      }
    }

    /**
     * If there are multiple valid merge bases, get_merge_base only returns the one with the highest id.
     */
    @Test
    void multipleValidMergeBases() throws SQLException {
      final int plan1 = merlinHelper.insertPlan(missionModelId);
      final int plan2 = merlinHelper.insertPlan(missionModelId);

      final int plan1Snapshot = createSnapshot(plan1);
      final int plan2Snapshot = createSnapshot(plan2);

      //Create artificial Merge Bases
      insertPlanLatestSnapshot(plan2, plan1Snapshot);
      insertPlanLatestSnapshot(plan1, plan2Snapshot);

      //Plan2Snapshot is created after Plan1Snapshot, therefore it must have a higher id
      assertEquals(plan2Snapshot, getMergeBaseFromPlanIds(plan1, plan2));

      try(final var statement = connection.createStatement()){
        statement.execute(
            //language=sql
            """
            delete from merlin.plan_latest_snapshot
            where snapshot_id = %d;
            """.formatted(plan2Snapshot));

        assertEquals(plan1Snapshot, getMergeBaseFromPlanIds(plan1, plan2));
      }
    }

    /**
     * The MB between two plans that are unrelated is null.
     */
    @Test
    void noValidMergeBases() throws SQLException{
      final int plan1 = merlinHelper.insertPlan(missionModelId);
      final int plan2 = merlinHelper.insertPlan(missionModelId);

      createSnapshot(plan1);
      final int plan2Snapshot = createSnapshot(plan2);

      try(final var statement = connection.createStatement()){
        final var res = statement.executeQuery(
            //language=sql
            """
            select merlin.get_merge_base(%d, %d);
            """.formatted(plan1, plan2Snapshot)
        );
        assertTrue(res.next());
        assertNull(res.getObject(1));
      }
    }
  }

  @Nested
  class MergeRequestTests{

    @Test
    void mergePermissionsUseTheRequestedFunction() throws SQLException {
      final String insufficientPrivilege = "42501";
      final var sourceOwner = merlinHelper.user;
      final int sourcePlan = merlinHelper.insertPlan(missionModelId, sourceOwner.name());
      // duplicatePlan assigns the target to a different test user.
      final int targetPlan = duplicatePlan(sourcePlan, "Target");
      final int requestId = createMergeRequest(targetPlan, sourcePlan);

      try (final var check = connection.prepareStatement(
          //language=sql
          "call permissions.check_merge_permissions(?::permissions.function_permission_key, ?, ?::json)")) {
        check.setInt(2, requestId);
        check.setString(3, sourceOwner.session());

        // The caller is the source plan owner
        // Only the *target* owner can review the merge or resolve conflicts, so these should fail
        for (final var operation : List.of("begin_merge", "cancel_merge", "commit_merge", "deny_merge",
                                           "set_resolution", "set_resolution_bulk")) {
          check.setString(1, operation);
          final var wrongOwner = assertThrows(SQLException.class, () -> check.execute(), operation);
          assertEquals(insufficientPrivilege, wrongOwner.getSQLState(), operation);
          final var expectedMessage = "Cannot run '%s': '%s' is not PLAN_OWNER on Target Plan %d (Target)."
              .formatted(operation, sourceOwner.name(), targetPlan);
          assertTrue(wrongOwner.getMessage().contains(expectedMessage), wrongOwner.getMessage());
        }

        // The source owner can withdraw their own proposal.
        check.setString(1, "withdraw_merge_rq");
        assertDoesNotThrow(() -> { check.execute(); });

        // Keep the withdrawal operation and switch callers. The viewer role has no withdrawal permission.
        check.setString(3, merlinHelper.viewer.session());
        final var missingPermission = assertThrows(SQLException.class, () -> check.execute());
        assertEquals(insufficientPrivilege, missingPermission.getSQLState());
        assertTrue(missingPermission.getMessage().contains("role 'viewer' is not permitted to run 'withdraw_merge_rq'"));
      }
    }

    /**
     * First, check that it fails if plan_id_supplying is invalid and plan_id_receiving is valid
     * Then, check that it fails if plan_id_supplying is valid and plan_id_receiving is invalid
     */
    @Test
    void createRequestFailsForNonexistentPlans() throws SQLException {
      final int planId = merlinHelper.insertPlan(missionModelId);

      final var exInvalidSupplying = assertThrows(SQLException.class, () -> createMergeRequest(planId, -1));
      assertTrue(exInvalidSupplying.getMessage().contains("Plan supplying changes (Plan -1) does not exist."));

      final var exInvalidReceiving = assertThrows(SQLException.class, () -> createMergeRequest(-1, planId));
      assertTrue(exInvalidReceiving.getMessage().contains("Plan receiving changes (Plan -1) does not exist."));
    }

    @Test
    void createRequestFailsForUnrelatedPlans() throws SQLException {
      final int plan1 = merlinHelper.insertPlan(missionModelId);
      final int plan2 = merlinHelper.insertPlan(missionModelId);

      //Creating a snapshot so that the error comes from create_merge_request, not get_merge_base
      createSnapshot(plan1);

      final var ex = assertThrows(SQLException.class, () -> createMergeRequest(plan1, plan2));
      assertTrue(ex.getMessage().contains("Cannot create merge request between unrelated plans."));
    }

    @Test
    void createRequestFailsBetweenPlanAndSelf() throws SQLException {
      final int plan = merlinHelper.insertPlan(missionModelId);

      final var ex = assertThrows(SQLException.class, () -> createMergeRequest(plan, plan));
      assertTrue(ex.getMessage().contains("Cannot create a merge request between a plan and itself."));
    }

    @Test
    void withdrawFailsForNonexistentRequest() {
      final var ex = assertThrows(SQLException.class, () -> withdrawMergeRequest(-1));
      assertTrue(ex.getMessage().contains("Merge request -1 does not exist. Cannot withdraw request."));
    }

    /**
     * If two plans have different bounds, a merge request cannot be created between them.
     */
    @Test
    void createRequestFailsBoundsDiffer() throws SQLException {
      final int planId = merlinHelper.insertPlan(missionModelId);
      final int childId = duplicatePlan(planId, "Child Plan");

      merlinHelper.insertActivity(childId);

      // Update the bounds of the parent plan
      merlinHelper.updatePlanDuration(planId, "24:00:00");

      // Merge request creation should fail
      final var ex1 = assertThrows(SQLException.class, () -> createMergeRequest(planId, childId));
      assertTrue(ex1.getMessage().contains("Cannot create merge request between plans with different bounds."));

      // Update the child so they have the same bounds
      merlinHelper.updatePlanDuration(childId, "24:00:00");

      // Merge request creation should succeed
      assertDoesNotThrow(() -> createMergeRequest(planId, childId));

      // Update the child so it has different bounds
      merlinHelper.updatePlanDuration(childId, "48:00:00");

      // Merge request creation should fail
      final var ex2 = assertThrows(SQLException.class, () -> createMergeRequest(planId, childId));
      assertTrue(ex2.getMessage().contains("Cannot create merge request between plans with different bounds."));
    }
  }

  /**
   * Note: Test names in this class are written as:
   * [Difference between Receiving and MergeBase][Difference between Supplying and MergeBase]ResolvesAs[Resolution]
   */
  @Nested
  class BeginMergeTests {
    @Test
    void beginMergeFailsOnInvalidRequestId() {
      final var ex = assertThrows(SQLException.class, () -> beginMerge(-1));
      assertTrue(ex.getMessage().contains("Request ID -1 is not present in merge_request table."));
    }

    /**
     * If the plan receiving changes has its bounds changed between a merge request being made
     * and the merge beginning, then the "begin_merge" method fails.
     */
    @Test
    void beginMergeReceivingBoundsChange() throws SQLException {
      final int planId = merlinHelper.insertPlan(missionModelId);
      final int childId = duplicatePlan(planId, "Child Plan");

      merlinHelper.insertActivity(childId);

      // Create a merge request
      final var mergeRQId = createMergeRequest(planId, childId);

      // Update the plan bounds
      merlinHelper.updatePlanDuration(planId, "24:00:00");

      // Attempt to begin a merge request
      final var ex = assertThrows(SQLException.class, () -> beginMerge(mergeRQId));

      assertTrue(ex.getMessage().contains("Cannot begin merge request between plans with different bounds."));

      unlockPlan(planId);
    }

    /**
     * If the plan supplying changes has its bounds changed between a merge request being made
     * and the merge beginning, then the merge succeeds as normal.
     * This is because the snapshot used in the merge request is unaffected by changes to the plan,
     * including bounds changes.
     */
    @Test
    void beginMergeSupplyingBoundsChange() throws SQLException {
      final int planId = merlinHelper.insertPlan(missionModelId);
      final int childId = duplicatePlan(planId, "Child Plan");

      merlinHelper.insertActivity(childId);

      // Create a merge request
      final var mergeRQId = createMergeRequest(planId, childId);

      // Update the child plan's bounds
      merlinHelper.updatePlanDuration(childId, "24:00:00");

      // Attempt to begin a merge request. This should succeed
      assertDoesNotThrow(() -> beginMerge(mergeRQId));

      unlockPlan(planId);
    }

    @Test
    void beginMergeUpdatesMergeBase() throws SQLException {
      final int planId = merlinHelper.insertPlan(missionModelId);
      final int childId = duplicatePlan(planId, "Child Plan");
      merlinHelper.insertActivity(childId); // Insert to avoid the NO-OP case in begin_merge
      final MergeRequest mergeRQ = getMergeRequest(createMergeRequest(planId, childId));
      assertEquals(getMergeBaseFromPlanIds(planId, childId), mergeRQ.mergeBaseSnapshot);

      // Artificially inject a new merge base.
      final int newMB = createSnapshot(planId);
      try(final var statement = connection.createStatement()){
        statement.execute(
            //language=sql
            """
            insert into merlin.plan_snapshot_parent(snapshot_id, parent_snapshot_id)
            VALUES (%d, %d);
            """.formatted(mergeRQ.supplyingSnapshot, newMB)
        );
      }
      assertEquals(newMB, getMergeBaseFromPlanIds(planId, childId));

      beginMerge(mergeRQ.requestId);
      final MergeRequest updatedMergeRQ = getMergeRequest(mergeRQ.requestId);
      assertEquals(newMB, updatedMergeRQ.mergeBaseSnapshot);

      unlockPlan(planId);
    }

    @Test
    void beginMergeNoChangesThrowsError() throws SQLException {
      final int planId = merlinHelper.insertPlan(missionModelId);
      merlinHelper.insertActivity(planId);
      final int childPlan = duplicatePlan(planId, "Child");

      final var ex = assertThrows(SQLException.class, () -> beginMerge(createMergeRequest(planId,childPlan)));
      assertTrue(ex.getMessage().contains("Cannot begin merge. The contents of the two plans are identical."));

      // Assert that the plan was not locked
      assertFalse(isPlanLocked(planId));
    }

    @Test
    void addReceivingResolvesAsNone() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int childPlan = duplicatePlan(basePlan, "Child Plan");
      final int activityId = merlinHelper.insertActivity(basePlan);
      // Insert to avoid NO-OP case in begin_merge
      final int noopDodger = merlinHelper.insertActivity(childPlan);
      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);
      final var stagedActs = getStagingAreaActivities(mergeRQ);
      final var conflicts = getConflictingActivities(mergeRQ);

      assertTrue(conflicts.isEmpty());
      assertFalse(stagedActs.isEmpty());
      assertEquals(2, stagedActs.size());
      assertEquals(activityId, stagedActs.get(0).activityId());
      assertEquals("none", stagedActs.get(0).changeType);
      assertEquals(noopDodger, stagedActs.get(1).activityId());
      assertEquals("add", stagedActs.get(1).changeType);

      unlockPlan(basePlan);
    }

    @Test
    void addSupplyingResolvesAsAdd() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int childPlan = duplicatePlan(basePlan, "Child Plan");
      final int activityId = merlinHelper.insertActivity(childPlan);

      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);
      final var stagedActs = getStagingAreaActivities(mergeRQ);
      final var conflicts = getConflictingActivities(mergeRQ);

      assertTrue(conflicts.isEmpty());
      assertFalse(stagedActs.isEmpty());
      assertEquals(1, stagedActs.size());
      assertEquals(activityId, stagedActs.get(0).activityId());
      assertEquals("add", stagedActs.get(0).changeType);

      unlockPlan(basePlan);
    }

    @Test
    void noneNoneResolvesAsNone() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(basePlan);
      final int childPlan = duplicatePlan(basePlan, "Child Plan");
      // Insert to avoid NO-OP case in begin_merge
      final int noopDodger = merlinHelper.insertActivity(childPlan);
      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);
      final var stagedActs = getStagingAreaActivities(mergeRQ);
      final var conflicts = getConflictingActivities(mergeRQ);

      assertTrue(conflicts.isEmpty());
      assertFalse(stagedActs.isEmpty());
      assertEquals(2, stagedActs.size());
      assertEquals(activityId, stagedActs.get(0).activityId());
      assertEquals("none", stagedActs.get(0).changeType);
      assertEquals(noopDodger, stagedActs.get(1).activityId());
      assertEquals("add", stagedActs.get(1).changeType);

      unlockPlan(basePlan);
    }

    @Test
    void noneModifyResolvesAsModify() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(basePlan);
      final int childPlan = duplicatePlan(basePlan, "Child Plan");
      final String newName = "Test";

      merlinHelper.updateActivityName(newName, activityId, childPlan);

      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);
      final var stagedActs = getStagingAreaActivities(mergeRQ);
      final var conflicts = getConflictingActivities(mergeRQ);

      assertTrue(conflicts.isEmpty());
      assertFalse(stagedActs.isEmpty());
      assertEquals(1, stagedActs.size());
      assertEquals(activityId, stagedActs.get(0).activityId());
      assertEquals("modify", stagedActs.get(0).changeType);

      unlockPlan(basePlan);
    }

    @Test
    void noneDeleteResolvesAsDelete() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(basePlan);
      final int childPlan = duplicatePlan(basePlan, "Child Plan");

      merlinHelper.deleteActivityDirective(childPlan, activityId);

      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);
      final var stagedActs = getStagingAreaActivities(mergeRQ);
      final var conflicts = getConflictingActivities(mergeRQ);

      assertTrue(conflicts.isEmpty());
      assertFalse(stagedActs.isEmpty());
      assertEquals(1, stagedActs.size());
      assertEquals(activityId, stagedActs.get(0).activityId());
      assertEquals("delete", stagedActs.get(0).changeType);

      unlockPlan(basePlan);
    }

    @Test
    void modifyNoneResolvesAsNone() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(basePlan);
      final int childPlan = duplicatePlan(basePlan, "Child Plan");
      final String newName = "Test";

      merlinHelper.updateActivityName(newName, activityId, basePlan);

      // Insert to avoid NO-OP case in begin_merge
      final int noopDodger = merlinHelper.insertActivity(childPlan);

      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);
      final var stagedActs = getStagingAreaActivities(mergeRQ);
      final var conflicts = getConflictingActivities(mergeRQ);

      assertTrue(conflicts.isEmpty());
      assertFalse(stagedActs.isEmpty());
      assertEquals(2, stagedActs.size());
      assertEquals(activityId, stagedActs.get(0).activityId());
      assertEquals("none", stagedActs.get(0).changeType);
      assertEquals(noopDodger, stagedActs.get(1).activityId());
      assertEquals("add", stagedActs.get(1).changeType);

      unlockPlan(basePlan);
    }

    @Test
    void identicalModifyModifyResolvesAsNone() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(basePlan);
      final int childPlan = duplicatePlan(basePlan, "Child Plan");
      final String newName = "Test";

      merlinHelper.updateActivityName(newName, activityId, basePlan);
      merlinHelper.updateActivityName("Different Revision Proof", activityId, childPlan);
      merlinHelper.updateActivityName(newName, activityId, childPlan);

      // Insert to avoid NO-OP case in begin_merge
      final int noopDodger = merlinHelper.insertActivity(childPlan);

      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);
      final var stagedActs = getStagingAreaActivities(mergeRQ);
      final var conflicts = getConflictingActivities(mergeRQ);

      assertTrue(conflicts.isEmpty());
      assertFalse(stagedActs.isEmpty());
      assertEquals(2, stagedActs.size());
      assertEquals(activityId, stagedActs.get(0).activityId());
      assertEquals("none", stagedActs.get(0).changeType);
      assertEquals(noopDodger, stagedActs.get(1).activityId());
      assertEquals("add", stagedActs.get(1).changeType);

      unlockPlan(basePlan);
    }

    @Test
    void lastModifiedByModifyModifyResolvesAsNone() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(basePlan);
      final String oldModifier = "PlanCollaborationTests";
      final String newModifierBase = "PlanCollaborationTests Requester";
      final String newModifierChild = "PlanCollaborationTests Reviewer";

      // add non-null last_modified_by to base plan before branching
      updateActivityLastModifiedBy(oldModifier, activityId, basePlan);
      final int childPlan = duplicatePlan(basePlan, "Child Plan");

      // verify last_modified_by changed as expected
      assertEquals(oldModifier, getActivityLastModifiedBy(activityId, basePlan));
      assertEquals(oldModifier, getActivityLastModifiedBy(activityId, childPlan));
      updateActivityLastModifiedBy(newModifierBase, activityId, basePlan);
      updateActivityLastModifiedBy(newModifierChild, activityId, childPlan);
      assertEquals(newModifierBase, getActivityLastModifiedBy(activityId, basePlan));
      assertEquals(newModifierChild, getActivityLastModifiedBy(activityId, childPlan));

      // Insert to avoid NO-OP case in begin_merge
      final int noopDodger = merlinHelper.insertActivity(childPlan);

      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);
      final var stagedActs = getStagingAreaActivities(mergeRQ);
      final var conflicts = getConflictingActivities(mergeRQ);

      assertTrue(conflicts.isEmpty());
      assertFalse(stagedActs.isEmpty());
      assertEquals(2, stagedActs.size());
      assertEquals(activityId, stagedActs.get(0).activityId());
      assertEquals("none", stagedActs.get(0).changeType);
      assertEquals(noopDodger, stagedActs.get(1).activityId());
      assertEquals("add", stagedActs.get(1).changeType);

      unlockPlan(basePlan);
    }

    @Test
    void createdByModifyModifyResolvesAsNone() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(basePlan);
      final String originalCreator = "PlanCollaborationTests";
      final String newCreatorBase = "PlanCollaborationTests Requester";
      final String newCreatorChild = "PlanCollaborationTests Reviewer";

      // add non-null created_by to base plan before branching
      updateActivityCreatedBy(originalCreator, activityId, basePlan);
      final int childPlan = duplicatePlan(basePlan, "Child Plan");

      // verify created_by changed as expected
      assertEquals(originalCreator, getActivityCreatedBy(activityId, basePlan));
      assertEquals(originalCreator, getActivityCreatedBy(activityId, childPlan));
      updateActivityCreatedBy(newCreatorBase, activityId, basePlan);
      updateActivityCreatedBy(newCreatorChild, activityId, childPlan);
      assertEquals(newCreatorBase, getActivityCreatedBy(activityId, basePlan));
      assertEquals(newCreatorChild, getActivityCreatedBy(activityId, childPlan));

      // Insert to avoid NO-OP case in begin_merge
      final int noopDodger = merlinHelper.insertActivity(childPlan);

      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);
      final var stagedActs = getStagingAreaActivities(mergeRQ);
      final var conflicts = getConflictingActivities(mergeRQ);

      assertTrue(conflicts.isEmpty());
      assertFalse(stagedActs.isEmpty());
      assertEquals(2, stagedActs.size());
      assertEquals(activityId, stagedActs.get(0).activityId());
      assertEquals("none", stagedActs.get(0).changeType);
      assertEquals(noopDodger, stagedActs.get(1).activityId());
      assertEquals("add", stagedActs.get(1).changeType);

      unlockPlan(basePlan);
    }

    @Test
    void differentModifyModifyResolvesAsConflict() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(basePlan);
      final int childPlan = duplicatePlan(basePlan, "Child Plan");
      final String newName = "Test";

      merlinHelper.updateActivityName(newName, activityId, basePlan);
      merlinHelper.updateActivityName("Different", activityId, childPlan);

      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);
      final var stagedActs = getStagingAreaActivities(mergeRQ);
      final var conflicts = getConflictingActivities(mergeRQ);

      assertTrue(stagedActs.isEmpty());
      assertFalse(conflicts.isEmpty());
      assertEquals(1, conflicts.size());
      assertEquals(activityId, conflicts.get(0).activityId());
      assertEquals("modify", conflicts.get(0).changeTypeReceiving);
      assertEquals("modify", conflicts.get(0).changeTypeSupplying);

      unlockPlan(basePlan);
    }

    @Test
    void modifyDeleteResolvesAsConflict() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(basePlan);
      final int childPlan = duplicatePlan(basePlan, "Child Plan");
      final String newName = "Test";

      merlinHelper.updateActivityName(newName, activityId, basePlan);
      merlinHelper.deleteActivityDirective(childPlan, activityId);

      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);
      final var stagedActs = getStagingAreaActivities(mergeRQ);
      final var conflicts = getConflictingActivities(mergeRQ);

      assertTrue(stagedActs.isEmpty());
      assertFalse(conflicts.isEmpty());
      assertEquals(1, conflicts.size());
      assertEquals(activityId, conflicts.get(0).activityId());
      assertEquals("modify", conflicts.get(0).changeTypeReceiving);
      assertEquals("delete", conflicts.get(0).changeTypeSupplying);

      unlockPlan(basePlan);
    }

    @Test
    void deleteNoneIsExcludedFromStageAndConflict() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(basePlan);
      final int childPlan = duplicatePlan(basePlan, "Child Plan");

      merlinHelper.deleteActivityDirective(basePlan, activityId);

      // Insert to avoid NO-OP case in begin_merge
      final int noopDodger = merlinHelper.insertActivity(childPlan);

      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);
      final var stagedActs = getStagingAreaActivities(mergeRQ);
      final var conflicts = getConflictingActivities(mergeRQ);

      assertEquals(1, stagedActs.size());
      assertEquals(noopDodger, stagedActs.get(0).activityId());
      assertEquals("add", stagedActs.get(0).changeType);
      assertTrue(conflicts.isEmpty());

      unlockPlan(basePlan);
    }

    @Test
    void deleteModifyIsAConflict() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(basePlan);
      final int childPlan = duplicatePlan(basePlan, "Child Plan");
      final String newName = "Test";

      merlinHelper.deleteActivityDirective(basePlan, activityId);
      merlinHelper.updateActivityName(newName, activityId, childPlan);

      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);
      final var stagedActs = getStagingAreaActivities(mergeRQ);
      final var conflicts = getConflictingActivities(mergeRQ);

      assertTrue(stagedActs.isEmpty());
      assertFalse(conflicts.isEmpty());
      assertEquals(1, conflicts.size());
      assertEquals(activityId, conflicts.get(0).activityId());
      assertEquals("delete", conflicts.get(0).changeTypeReceiving);
      assertEquals("modify", conflicts.get(0).changeTypeSupplying);

      unlockPlan(basePlan);
    }

    @Test
    void deleteDeleteIsExcludedFromStageAndConflict() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(basePlan);
      final int childPlan = duplicatePlan(basePlan, "Child Plan");

      merlinHelper.deleteActivityDirective(basePlan, activityId);
      merlinHelper.deleteActivityDirective(childPlan, activityId);

      // Insert to avoid NO-OP case in begin_merge
      final int noopDodger = merlinHelper.insertActivity(childPlan);

      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);
      final var stagedActs = getStagingAreaActivities(mergeRQ);
      final var conflicts = getConflictingActivities(mergeRQ);

      assertEquals(1, stagedActs.size());
      assertEquals(noopDodger, stagedActs.get(0).activityId());
      assertEquals("add", stagedActs.get(0).changeType);
      assertTrue(conflicts.isEmpty());

      unlockPlan(basePlan);
    }

  }

  @Nested
  class CommitMergeTests{
    @Test
    void commitMergeFailsForNonexistentId() {
      final var ex = assertThrows(SQLException.class, () -> commitMerge(-1));
      assertTrue(ex.getMessage().contains("Invalid merge request id -1."));
    }

    @Test
    void commitMergeFailsIfConflictsExist() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(basePlan);
      final int childPlan = duplicatePlan(basePlan, "Child");

      merlinHelper.updateActivityName("BasePlan", activityId, basePlan);
      merlinHelper.updateActivityName("ChildPlan", activityId, childPlan);

      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);

      final var ex = assertThrows(SQLException.class, () -> commitMerge(mergeRQ));
      assertTrue(ex.getMessage().contains("There are unresolved conflicts in merge request "+mergeRQ+". Cannot commit merge."));
    }

    @Test
    void commitMergeSucceedsIfAllConflictsAreResolved() throws SQLException{
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int modifyModifyActivityId = merlinHelper.insertActivity(basePlan);
      final int modifyDeleteActivityId = merlinHelper.insertActivity(basePlan);
      final int deleteModifyActivityId = merlinHelper.insertActivity(basePlan);
      final int childPlan = duplicatePlan(basePlan, "Child");

      merlinHelper.updateActivityName("BaseActivity1", modifyModifyActivityId, basePlan);
      merlinHelper.updateActivityName("ChildActivity1", modifyModifyActivityId, childPlan);

      merlinHelper.updateActivityName("BaseActivity2", modifyDeleteActivityId, basePlan);
      merlinHelper.deleteActivityDirective(childPlan, modifyDeleteActivityId);

      merlinHelper.deleteActivityDirective(basePlan, deleteModifyActivityId);
      merlinHelper.updateActivityName("ChildActivity2", deleteModifyActivityId, childPlan);

      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);

      final var conflicts = getConflictingActivities(mergeRQ);
      final var stagingArea = getStagingAreaActivities(mergeRQ);
      assertFalse(conflicts.isEmpty());
      assertEquals(3, conflicts.size());
      assertTrue(stagingArea.isEmpty());

      for(final var conflict : conflicts){
        setResolution(mergeRQ, conflict.activityId(), "receiving");
      }

      commitMerge(mergeRQ);
    }

    /**
     * This method tests the commit merge succeeds even if all non-conflicting changes are present.
     * This is also the test that checks the complete workflow with the largest amount of activities (425)
     */
    @Test
    void commitMergeSucceedsIfNoConflictsExist() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int[] baseActivities = new int[200];
      for(int i = 0; i < baseActivities.length; ++i){
        baseActivities[i] = merlinHelper.insertActivity(basePlan, "00:00:"+(i%60));
      }

      final int childPlan = duplicatePlan(basePlan, "Child");
      for(int i = 0; i < 200; ++i){
        merlinHelper.insertActivity(childPlan, "00:00:"+(i%60));
      }

      /*
        Does the following non-conflicting updates:
         -- leave the first 50 activities untouched
         -- delete the next 25 from the parent
         -- delete the next 25 from the child
         -- modify the next 50 in the parent
         -- modify the next 50 in the child
         -- add 25 activities to the parent
       */
      for(int i = 50;  i < 75;  ++i) { merlinHelper.deleteActivityDirective(basePlan, baseActivities[i]); }
      for(int i = 75;  i < 100; ++i) { merlinHelper.deleteActivityDirective(childPlan, baseActivities[i]); }
      for(int i = 100; i < 150; ++i) { merlinHelper.updateActivityName("Renamed Activity " + i, baseActivities[i], basePlan); }
      for(int i = 150; i < 200; ++i) { merlinHelper.updateActivityName("Renamed Activity " + i, baseActivities[i], childPlan); }
      for(int i = 0;   i < 25;  ++i) { merlinHelper.insertActivity(basePlan); }

      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);
      commitMerge(mergeRQ);
      //assert that all activities are included now
      assertEquals(375, merlinHelper.getActivities(basePlan).size()); //425-50
    }

    @Test
    void modifyAndDeletesApplyCorrectly() throws SQLException {
      /*
      Checks:
      -- modify uncontested supplying applies
      -- delete uncontested supplying applies
      -- modify contested supplying applies
      -- modify contested receiving does nothing
      -- delete contested supplying applies
      -- delete contested receiving applies
       */

      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int modifyUncontestedActId = merlinHelper.insertActivity(basePlan);
      final int deleteUncontestedActId = merlinHelper.insertActivity(basePlan);
      final int modifyContestedSupplyingActId = merlinHelper.insertActivity(basePlan);
      final int modifyContestedReceivingActId = merlinHelper.insertActivity(basePlan);
      final int deleteContestedSupplyingResolveSupplyingActId = merlinHelper.insertActivity(basePlan);
      final int deleteContestedSupplyingResolveReceivingActId = merlinHelper.insertActivity(basePlan);
      final int deleteContestedReceivingResolveReceivingActId = merlinHelper.insertActivity(basePlan);
      final int deleteContestedReceivingResolveSupplyingActId = merlinHelper.insertActivity(basePlan);
      final int childPlan = duplicatePlan(basePlan, "Child");

      assertEquals(8, merlinHelper.getActivities(basePlan).size());
      assertEquals(8, merlinHelper.getActivities(childPlan).size());

      merlinHelper.updateActivityName("Test", modifyUncontestedActId, childPlan);

      merlinHelper.deleteActivityDirective(childPlan, deleteUncontestedActId);

      merlinHelper.updateActivityName("Modify Contested Supplying Parent", modifyContestedSupplyingActId, basePlan);
      merlinHelper.updateActivityName("Modify Contested Supplying Child", modifyContestedSupplyingActId, childPlan);

      merlinHelper.updateActivityName("Modify Contested Receiving Parent", modifyContestedReceivingActId, basePlan);
      merlinHelper.updateActivityName("Modify Contested Receiving Child", modifyContestedReceivingActId, childPlan);

      merlinHelper.updateActivityName("Delete Contested Supplying Parent Resolve Supplying", deleteContestedSupplyingResolveSupplyingActId, basePlan);
      merlinHelper.deleteActivityDirective(childPlan, deleteContestedSupplyingResolveSupplyingActId);

      merlinHelper.updateActivityName("Delete Contested Supplying Parent Resolve Receiving", deleteContestedSupplyingResolveReceivingActId, basePlan);
      merlinHelper.deleteActivityDirective(childPlan, deleteContestedSupplyingResolveReceivingActId);

      merlinHelper.deleteActivityDirective(basePlan, deleteContestedReceivingResolveReceivingActId);
      merlinHelper.updateActivityName("Delete Contested Receiving Child Resolve Receiving", deleteContestedReceivingResolveReceivingActId, childPlan);

      merlinHelper.deleteActivityDirective(basePlan, deleteContestedReceivingResolveSupplyingActId);
      merlinHelper.updateActivityName("Delete Contested Receiving Child Resolve Supplying", deleteContestedReceivingResolveSupplyingActId, childPlan);

      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);

      assertEquals(6, getConflictingActivities(mergeRQ).size());
      setResolution(mergeRQ, modifyContestedSupplyingActId, "supplying");
      setResolution(mergeRQ, modifyContestedReceivingActId, "receiving");
      setResolution(mergeRQ, deleteContestedSupplyingResolveSupplyingActId, "supplying");
      setResolution(mergeRQ, deleteContestedSupplyingResolveReceivingActId, "receiving");
      setResolution(mergeRQ, deleteContestedReceivingResolveReceivingActId, "receiving");
      setResolution(mergeRQ, deleteContestedReceivingResolveSupplyingActId, "supplying");

      final Activity muActivityBefore = merlinHelper.getActivity(basePlan, modifyUncontestedActId);
      final Activity mcsActivityBefore = merlinHelper.getActivity(basePlan, modifyContestedSupplyingActId);
      final Activity mcrActivityBefore = merlinHelper.getActivity(basePlan, modifyContestedReceivingActId);
      final Activity dcsActivityBefore = merlinHelper.getActivity(basePlan, deleteContestedSupplyingResolveReceivingActId);

      commitMerge(mergeRQ);

      final var postMergeActivities = merlinHelper.getActivities(basePlan);

      assertEquals(5, postMergeActivities.size());
      assertEquals(5, merlinHelper.getActivities(childPlan).size());

      for (Activity activity : postMergeActivities) {
        if (activity.activityId() == muActivityBefore.activityId()) {
          final var muActivityChild = merlinHelper.getActivity(childPlan, modifyUncontestedActId);
          // validate all shared properties
          assertActivityEquals(muActivityChild, activity);
        } else if (activity.activityId() == mcsActivityBefore.activityId()) {
          final var mcsActivityChild = merlinHelper.getActivity(childPlan, modifyContestedSupplyingActId);
          // validate all shared properties
          assertActivityEquals(mcsActivityChild, activity);
        } else if (activity.activityId() == mcrActivityBefore.activityId()) {
          // validate all shared properties
          assertActivityEquals(mcrActivityBefore, activity);
        } else if (activity.activityId() == deleteContestedSupplyingResolveReceivingActId) {
          // validate all shared properties
          assertActivityEquals(dcsActivityBefore, activity);
        } else if (activity.activityId() == deleteContestedReceivingResolveSupplyingActId) {
          // validate all shared properties
          assertActivityEquals(merlinHelper.getActivity(childPlan, deleteContestedReceivingResolveSupplyingActId), activity);
        } else fail();
      }
    }

    @Test
    void commitMergeCleansUpSuccessfully() throws SQLException{
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int conflictActivityId = merlinHelper.insertActivity(basePlan);
      final int childPlan = duplicatePlan(basePlan, "Child");
      for(int i = 0; i < 5; ++i){ merlinHelper.insertActivity(basePlan, "00:00:"+(i%60)); }
      for(int i = 0; i < 5; ++i){ merlinHelper.insertActivity(basePlan, "00:00:"+(i%60)); }

      merlinHelper.updateActivityName("Conflict!", conflictActivityId, basePlan);
      merlinHelper.updateActivityName("Conflict >:-)", conflictActivityId, childPlan);

      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);

      final var conflicts = getConflictingActivities(mergeRQ);
      final var stagingArea = getStagingAreaActivities(mergeRQ);
      assertFalse(conflicts.isEmpty());
      assertEquals(1, conflicts.size());
      assertFalse(stagingArea.isEmpty());
      assertEquals(10, stagingArea.size());

      setResolution(mergeRQ, conflictActivityId, "receiving");
      commitMerge(mergeRQ);

      assertTrue(getConflictingActivities(mergeRQ).isEmpty());
      assertTrue(getConflictingActivities(mergeRQ).isEmpty());
      assertFalse(isPlanLocked(basePlan));
      assertEquals("accepted", getMergeRequest(mergeRQ).status);
    }
  }

  @Nested
  class SiblingMergeTests{
    /*
     * If the both sibling modify the same activity, this will produce a conflict.
     * The resulting activity will be whichever version was chosen.
     */
    @Test
    void modifyModifyConflict() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int helloActivityId = merlinHelper.insertActivity(basePlan);
      final int worldActivityId = merlinHelper.insertActivity(basePlan);
      final int helloTestChild = duplicatePlan(basePlan, "Renames Act. 1 \"Hello\", Renames Act. 2 \"Test\"");
      final int testWorldChild = duplicatePlan(basePlan, "Renames Act. 1 \"Test\", Renames Act. 2 \"World\"");

      merlinHelper.updateActivityName("Hello", helloActivityId, helloTestChild);
      merlinHelper.updateActivityName("Test", worldActivityId, helloTestChild);

      merlinHelper.updateActivityName("Test", helloActivityId, testWorldChild);
      merlinHelper.updateActivityName("World", worldActivityId, testWorldChild);

      // Merge Hello-Test Child
      final int mergeRQ1 = createMergeRequest(basePlan, helloTestChild);
      beginMerge(mergeRQ1);
      final var stagedActs1 = getStagingAreaActivities(mergeRQ1);
      final var conflicts1 = getConflictingActivities(mergeRQ1);

      assertTrue(conflicts1.isEmpty());
      assertEquals(2, stagedActs1.size());
      assertTrue(stagedActs1.containsAll(List.of(
          new StagingAreaActivity(helloActivityId, "modify"),
          new StagingAreaActivity(worldActivityId, "modify"))));

      commitMerge(mergeRQ1);

      // Merge Test-World Child
      final int mergeRQ2 = createMergeRequest(basePlan, testWorldChild);
      beginMerge(mergeRQ2);
      final var stagedActs2 = getStagingAreaActivities(mergeRQ2);
      final var conflicts2 = getConflictingActivities(mergeRQ2);

      assertTrue(stagedActs2.isEmpty());
      assertEquals(2, conflicts2.size());
      assertTrue(conflicts2.containsAll(List.of(
          new ConflictingActivity(helloActivityId, "modify", "modify"),
          new ConflictingActivity(worldActivityId, "modify", "modify"))));

      setResolution(mergeRQ2, helloActivityId, "receiving");
      setResolution(mergeRQ2, worldActivityId, "supplying");

      commitMerge(mergeRQ2);

      // Validate the final state of the plan
      final var activities = merlinHelper.getActivities(basePlan);
      assertEquals(2, activities.size());

      assertEquals(helloActivityId, activities.get(0).activityId());
      assertEquals("Hello", activities.get(0).name());

      assertEquals(worldActivityId, activities.get(1).activityId());
      assertEquals("World", activities.get(1).name());
    }

    /*
     * If one sibling modifies the same activity the other deletes, this will produce a conflict.
     * The resulting activity will be whichever version was chosen.
     */
    @Test
    void deleteModifyConflict() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int activityId1 = merlinHelper.insertActivity(basePlan);
      final int activityId2 = merlinHelper.insertActivity(basePlan);
      final int deleteModifyChild = duplicatePlan(basePlan, "Deletes Act. 1, Modifies Act. 2");
      final int modifyDeleteChild = duplicatePlan(basePlan, "Modifies Act. 1, Deletes Act. 2");

      final String newName = "Test";

      merlinHelper.deleteActivityDirective(deleteModifyChild, activityId1);
      merlinHelper.updateActivityName(newName, activityId2, deleteModifyChild);

      merlinHelper.updateActivityName(newName, activityId1, modifyDeleteChild);
      merlinHelper.deleteActivityDirective(modifyDeleteChild, activityId2);

      // Merge Delete-Modify Child
      final int mergeRQ1 = createMergeRequest(basePlan, deleteModifyChild);
      beginMerge(mergeRQ1);
      final var stagedActs1 = getStagingAreaActivities(mergeRQ1);
      final var conflicts1 = getConflictingActivities(mergeRQ1);

      assertTrue(conflicts1.isEmpty());
      assertEquals(2, stagedActs1.size());
      assertTrue(stagedActs1.containsAll(List.of(
          new StagingAreaActivity(activityId1, "delete"),
          new StagingAreaActivity(activityId2, "modify"))));

      commitMerge(mergeRQ1);

      // Merge Modify-Delete Child
      final int mergeRQ2 = createMergeRequest(basePlan, modifyDeleteChild);
      beginMerge(mergeRQ2);
      final var stagedActs2 = getStagingAreaActivities(mergeRQ2);
      final var conflicts2 = getConflictingActivities(mergeRQ2);

      assertTrue(stagedActs2.isEmpty());
      assertEquals(2, conflicts2.size());
      assertTrue(conflicts2.containsAll(List.of(
          new ConflictingActivity(activityId1, "modify", "delete"),
          new ConflictingActivity(activityId2, "delete", "modify"))));

      setResolution(mergeRQ2, activityId1, "receiving");
      setResolution(mergeRQ2, activityId2, "supplying");

      commitMerge(mergeRQ2);

      // Validate the final state of the plan
      assertTrue(merlinHelper.getActivities(basePlan).isEmpty());
    }

    /*
     * If the first sibling deletes an activity and the second one doesn't touch it, the activity will remain deleted.
     */
    @Test
    void deleteUntouchedPersists() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int deletedActivityId = merlinHelper.insertActivity(basePlan);
      final int deleteChild = duplicatePlan(basePlan, "Deletes Act. 1");
      final int addChild = duplicatePlan(basePlan, "Adds Act. 2");

      merlinHelper.deleteActivityDirective(deleteChild, deletedActivityId);

      final var addedActivityId = merlinHelper.insertActivity(addChild);

      // Merge Delete Child
      final int mergeRQ1 = createMergeRequest(basePlan, deleteChild);
      beginMerge(mergeRQ1);
      final var stagedActs1 = getStagingAreaActivities(mergeRQ1);
      final var conflicts1 = getConflictingActivities(mergeRQ1);

      assertTrue(conflicts1.isEmpty());
      assertEquals(1, stagedActs1.size());
      assertEquals(new StagingAreaActivity(deletedActivityId, "delete"), stagedActs1.get(0));

      commitMerge(mergeRQ1);

      // Merge Add Child
      final int mergeRQ2 = createMergeRequest(basePlan, addChild);
      beginMerge(mergeRQ2);
      final var stagedActs2 = getStagingAreaActivities(mergeRQ2);
      final var conflicts2 = getConflictingActivities(mergeRQ2);

      assertTrue(conflicts2.isEmpty());
      assertEquals(1, stagedActs2.size());
      assertEquals(new StagingAreaActivity(addedActivityId, "add"), stagedActs2.get(0));

      commitMerge(mergeRQ2);

      // Validate the final state of the plan
      final var activities = merlinHelper.getActivities(basePlan);
      assertEquals(1, activities.size());
      assertEquals(addedActivityId, activities.get(0).activityId());
    }

    /*
     * If the first sibling modifies an activity and the second one doesn't touch it, the modification will persist.
     */
    @Test
    void ModifyUntouchedPersists() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int modifyActivityId = merlinHelper.insertActivity(basePlan);
      final int modifyChild = duplicatePlan(basePlan, "Modifies Act. 1");
      final int addChild = duplicatePlan(basePlan, "Adds Act. 2");

      final String newName = "Test";

      merlinHelper.updateActivityName(newName, modifyActivityId, modifyChild);

      final var addedActivityId = merlinHelper.insertActivity(addChild);

      // Merge Modify Child
      final int mergeRQ1 = createMergeRequest(basePlan, modifyChild);
      beginMerge(mergeRQ1);
      final var stagedActs1 = getStagingAreaActivities(mergeRQ1);
      final var conflicts1 = getConflictingActivities(mergeRQ1);

      assertTrue(conflicts1.isEmpty());
      assertEquals(1, stagedActs1.size());
      assertEquals(new StagingAreaActivity(modifyActivityId, "modify"), stagedActs1.get(0));

      commitMerge(mergeRQ1);

      // Merge Add Child
      final int mergeRQ2 = createMergeRequest(basePlan, addChild);
      beginMerge(mergeRQ2);
      final var stagedActs2 = getStagingAreaActivities(mergeRQ2);
      final var conflicts2 = getConflictingActivities(mergeRQ2);

      assertTrue(conflicts2.isEmpty());
      assertEquals(2, stagedActs2.size());
      assertTrue(stagedActs2.containsAll(List.of(
          new StagingAreaActivity(modifyActivityId, "none"),
          new StagingAreaActivity(addedActivityId, "add"))));

      commitMerge(mergeRQ2);

      // Validate the final state of the plan
      final var activities = merlinHelper.getActivities(basePlan);
      assertEquals(2, activities.size());

      assertEquals(modifyActivityId, activities.get(0).activityId());
      assertEquals(newName, activities.get(0).name());

      assertEquals(addedActivityId, activities.get(1).activityId());
    }
  }

  @Nested
  class MergeStateMachineTests{
    @Test
    void cancelFailsForInvalidId() {
      final var ex = assertThrows(SQLException.class, () -> cancelMerge(-1));
      assertTrue(ex.getMessage().contains("Invalid merge request id -1."));
    }

    @Test
    void denyFailsForInvalidId() {
      final var ex = assertThrows(SQLException.class, () -> denyMerge(-1));
      assertTrue(ex.getMessage().contains("Invalid merge request id -1."));
    }

    @Test
    void withdrawFailsForInvalidId() {
      final var ex = assertThrows(SQLException.class, () -> withdrawMergeRequest(-1));
      assertTrue(ex.getMessage().contains("Merge request -1 does not exist. Cannot withdraw request."));
    }

    @Test
    void defaultStateOfMergeRequestIsPendingStatus() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int childPlan = duplicatePlan(basePlan, "Child");
      final MergeRequest mergeRequest = getMergeRequest(createMergeRequest(basePlan, childPlan));
      assertEquals("pending", mergeRequest.status);
    }

    @ParameterizedTest
    @ValueSource(strings = {"withdrawn", "accepted", "rejected", "in-progress"})
    void beginMergeFailsOnNonPendingStatus(String status) throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int childPlan = duplicatePlan(basePlan, "Child");
      merlinHelper.insertActivity(childPlan);
      final int mergeRQ = createMergeRequest(basePlan, childPlan);

      setMergeRequestStatus(mergeRQ, status);

      final var ex = assertThrows(SQLException.class, () -> beginMerge(mergeRQ));
      assertTrue(ex.getMessage().contains("Cannot begin request. Merge request "+mergeRQ+" is not in pending state."));
    }

    @Test
    void beginMergeSucceedsOnPendingStatus() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int childPlan = duplicatePlan(basePlan, "Child");
      merlinHelper.insertActivity(childPlan);
      final int mergeRQ = createMergeRequest(basePlan, childPlan);

      setMergeRequestStatus(mergeRQ, "pending");
      assertDoesNotThrow(() -> beginMerge(mergeRQ));
    }

    @ParameterizedTest
    @ValueSource(strings = {"accepted", "rejected", "in-progress"})
    void withdrawFailsAcceptedRejectedInProgress(String status) throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int childPlan = duplicatePlan(basePlan, "Child");
      merlinHelper.insertActivity(childPlan);
      final int mergeRQ = createMergeRequest(basePlan, childPlan);

      setMergeRequestStatus(mergeRQ, status);

      final var ex = assertThrows(SQLException.class, () -> withdrawMergeRequest(mergeRQ));
      assertTrue(ex.getMessage().contains("Cannot withdraw request."));
    }

    @ParameterizedTest
    @ValueSource(strings = {"pending", "withdrawn"})
    void withdrawSucceedsPendingOrWithdrawnStatus(String status) throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int childPlan = duplicatePlan(basePlan, "Child");
      merlinHelper.insertActivity(childPlan);
      final int mergeRQ = createMergeRequest(basePlan, childPlan);

      setMergeRequestStatus(mergeRQ, status);

      assertDoesNotThrow(() -> withdrawMergeRequest(mergeRQ));
    }

    @ParameterizedTest
    @ValueSource(strings = {"withdrawn", "accepted", "rejected"})
    void cancelFailsWithdrawnAcceptedRejected(String status) throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int childPlan = duplicatePlan(basePlan, "Child");
      merlinHelper.insertActivity(childPlan);
      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);

      setMergeRequestStatus(mergeRQ, status);

      final var ex = assertThrows(SQLException.class, () -> cancelMerge(mergeRQ));
      assertTrue(ex.getMessage().contains("Cannot cancel merge."));
    }

    @ParameterizedTest
    @ValueSource(strings = {"pending", "in-progress"})
    void cancelSucceedsInProgressOrPendingStatus(String status) throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int childPlan = duplicatePlan(basePlan, "Child");
      merlinHelper.insertActivity(childPlan);
      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);

      setMergeRequestStatus(mergeRQ, status);
      assertDoesNotThrow(() -> cancelMerge(mergeRQ));
    }

    @ParameterizedTest
    @ValueSource(strings = {"withdrawn", "pending", "accepted", "rejected"})
    void denyFailsNonInProgressStatus(String status) throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int childPlan = duplicatePlan(basePlan, "Child");
      merlinHelper.insertActivity(childPlan);
      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);

      setMergeRequestStatus(mergeRQ, status);

      final var ex = assertThrows(SQLException.class, () -> denyMerge(mergeRQ));
      assertTrue(ex.getMessage().contains("Cannot reject merge not in progress."));
    }

    @Test
    void denySucceedsInProgressStatus() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int childPlan = duplicatePlan(basePlan, "Child");
      merlinHelper.insertActivity(childPlan);
      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);
      setMergeRequestStatus(mergeRQ, "in-progress");
      assertDoesNotThrow(() -> denyMerge(mergeRQ));
    }

    @ParameterizedTest
    @ValueSource(strings = {"withdrawn", "pending", "accepted", "rejected"})
    void commitFailsNonInProgressStatus(String status) throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int childPlan = duplicatePlan(basePlan, "Child");
      merlinHelper.insertActivity(childPlan);
      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);

      setMergeRequestStatus(mergeRQ, status);

      final var ex = assertThrows(SQLException.class, () -> commitMerge(mergeRQ));
      assertTrue(ex.getMessage().contains("Cannot commit a merge request that is not in-progress."));
    }

    @Test
    void commitOnlySucceedsOnInProgressStatus() throws SQLException {
      final int basePlan = merlinHelper.insertPlan(missionModelId);
      final int childPlan = duplicatePlan(basePlan, "Child");
      merlinHelper.insertActivity(childPlan);
      final int mergeRQ = createMergeRequest(basePlan, childPlan);
      beginMerge(mergeRQ);

      setMergeRequestStatus(mergeRQ, "in-progress");
      assertDoesNotThrow(() -> commitMerge(mergeRQ));
    }

    /**
     * Validates that the status of only the withdrawn request is set to "withdrawn"
     */
    @Test
    void withdrawCleansUpSuccessfully() throws SQLException {
      final int basePlan1 = merlinHelper.insertPlan(missionModelId);
      final int basePlan2 = merlinHelper.insertPlan(missionModelId);
      final int childPlan1 = duplicatePlan(basePlan1, "Child of Base Plan 1");
      final int childPlan2 = duplicatePlan(basePlan2, "Child of Base Plan 2");
      final int mergeRQ1 = createMergeRequest(basePlan1, childPlan1);
      final int mergeRQ2 = createMergeRequest(basePlan2, childPlan2);

      assertEquals("pending", getMergeRequest(mergeRQ1).status);
      assertEquals("pending", getMergeRequest(mergeRQ2).status);

      withdrawMergeRequest(mergeRQ1);

      assertEquals("withdrawn", getMergeRequest(mergeRQ1).status);
      assertEquals("pending", getMergeRequest(mergeRQ2).status);
    }

    /**
     * Validates that the status of only the denied request is set to "rejected"
     * And that the plan receiving changes is unlocked
     * And that the Merge Staging Area and Conflicting Activities no longer contains data relevant for the denied merge.
     */
    @Test
    void denyCleansUpSuccessfully() throws SQLException {
      final int basePlan1 = merlinHelper.insertPlan(missionModelId);
      final int basePlan2 = merlinHelper.insertPlan(missionModelId);
      final int baseActivity1 = merlinHelper.insertActivity(basePlan1);
      final int baseActivity2 = merlinHelper.insertActivity(basePlan2);

      final int childPlan1 = duplicatePlan(basePlan1, "Child of Base Plan 1");
      final int childPlan2 = duplicatePlan(basePlan2, "Child of Base Plan 2");
      final int childActivity1 = merlinHelper.insertActivity(childPlan1);
      final int childActivity2 = merlinHelper.insertActivity(childPlan2);

      merlinHelper.updateActivityName("Conflict 1 Base", baseActivity1, basePlan1);
      merlinHelper.updateActivityName("Conflict 2 Base", baseActivity2, basePlan2);

      merlinHelper.updateActivityName("Conflict 1 Child", baseActivity1, childPlan1);
      merlinHelper.updateActivityName("Conflict 2 Child", baseActivity2, childPlan2);

      final int mergeRQ1 = createMergeRequest(basePlan1, childPlan1);
      final int mergeRQ2 = createMergeRequest(basePlan2, childPlan2);

      beginMerge(mergeRQ1);
      beginMerge(mergeRQ2);

      //Assert the request status
      assertEquals("in-progress", getMergeRequest(mergeRQ1).status);
      assertEquals("in-progress", getMergeRequest(mergeRQ2).status);

      //Assert the staging area
      assertEquals(1, getStagingAreaActivities(mergeRQ1).size());
      assertEquals(childActivity1, getStagingAreaActivities(mergeRQ1).get(0).activityId());
      assertEquals(1, getStagingAreaActivities(mergeRQ2).size());
      assertEquals(childActivity2, getStagingAreaActivities(mergeRQ2).get(0).activityId());

      //Assert the conflict
      assertEquals(1, getConflictingActivities(mergeRQ1).size());
      assertEquals(baseActivity1, getConflictingActivities(mergeRQ1).get(0).activityId());
      assertEquals(1, getConflictingActivities(mergeRQ2).size());
      assertEquals(baseActivity2, getConflictingActivities(mergeRQ2).get(0).activityId());

      //Assert both plans are locked
      assertTrue(isPlanLocked(basePlan1));
      assertTrue(isPlanLocked(basePlan2));

      denyMerge(mergeRQ1);

      //Assert the request status
      assertEquals("rejected", getMergeRequest(mergeRQ1).status);
      assertEquals("in-progress", getMergeRequest(mergeRQ2).status);

      //Assert the staging area
      assertTrue(getStagingAreaActivities(mergeRQ1).isEmpty());
      assertEquals(1, getStagingAreaActivities(mergeRQ2).size());
      assertEquals(childActivity2, getStagingAreaActivities(mergeRQ2).get(0).activityId());

      //Assert the conflict
      assertTrue(getConflictingActivities(mergeRQ1).isEmpty());
      assertEquals(1, getConflictingActivities(mergeRQ2).size());
      assertEquals(baseActivity2, getConflictingActivities(mergeRQ2).get(0).activityId());

      //Assert only the in-progress merge is now locked
      assertFalse(isPlanLocked(basePlan1));
      assertTrue(isPlanLocked(basePlan2));
    }

    /**
     * Validates that the status of only the denied request is set to "pending"
     * And that the plan receiving changes is unlocked
     * And that the Merge Staging Area and Conflicting Activities no longer contains data relevant for the canceled merge.
     */
    @Test
    void cancelCleansUpSuccessfully() throws SQLException {
      final int basePlan1 = merlinHelper.insertPlan(missionModelId);
      final int basePlan2 = merlinHelper.insertPlan(missionModelId);
      final int baseActivity1 = merlinHelper.insertActivity(basePlan1);
      final int baseActivity2 = merlinHelper.insertActivity(basePlan2);

      final int childPlan1 = duplicatePlan(basePlan1, "Child of Base Plan 1");
      final int childPlan2 = duplicatePlan(basePlan2, "Child of Base Plan 2");
      final int childActivity1 = merlinHelper.insertActivity(childPlan1);
      final int childActivity2 = merlinHelper.insertActivity(childPlan2);

      merlinHelper.updateActivityName("Conflict 1 Base", baseActivity1, basePlan1);
      merlinHelper.updateActivityName("Conflict 2 Base", baseActivity2, basePlan2);

      merlinHelper.updateActivityName("Conflict 1 Child", baseActivity1, childPlan1);
      merlinHelper.updateActivityName("Conflict 2 Child", baseActivity2, childPlan2);

      final int mergeRQ1 = createMergeRequest(basePlan1, childPlan1);
      final int mergeRQ2 = createMergeRequest(basePlan2, childPlan2);

      beginMerge(mergeRQ1);
      beginMerge(mergeRQ2);

      //Assert the request status
      assertEquals("in-progress", getMergeRequest(mergeRQ1).status);
      assertEquals("in-progress", getMergeRequest(mergeRQ2).status);

      //Assert the staging area
      assertEquals(1, getStagingAreaActivities(mergeRQ1).size());
      assertEquals(childActivity1, getStagingAreaActivities(mergeRQ1).get(0).activityId());
      assertEquals(1, getStagingAreaActivities(mergeRQ2).size());
      assertEquals(childActivity2, getStagingAreaActivities(mergeRQ2).get(0).activityId());

      //Assert the conflict
      assertEquals(1, getConflictingActivities(mergeRQ1).size());
      assertEquals(baseActivity1, getConflictingActivities(mergeRQ1).get(0).activityId());
      assertEquals(1, getConflictingActivities(mergeRQ2).size());
      assertEquals(baseActivity2, getConflictingActivities(mergeRQ2).get(0).activityId());

      //Assert both plans are locked
      assertTrue(isPlanLocked(basePlan1));
      assertTrue(isPlanLocked(basePlan2));

      cancelMerge(mergeRQ1);

      //Assert the request status
      assertEquals("pending", getMergeRequest(mergeRQ1).status);
      assertEquals("in-progress", getMergeRequest(mergeRQ2).status);

      //Assert the staging area
      assertTrue(getStagingAreaActivities(mergeRQ1).isEmpty());
      assertEquals(1, getStagingAreaActivities(mergeRQ2).size());
      assertEquals(childActivity2, getStagingAreaActivities(mergeRQ2).get(0).activityId());

      //Assert the conflict
      assertTrue(getConflictingActivities(mergeRQ1).isEmpty());
      assertEquals(1, getConflictingActivities(mergeRQ2).size());
      assertEquals(baseActivity2, getConflictingActivities(mergeRQ2).get(0).activityId());

      //Assert only the in-progress merge is now locked
      assertFalse(isPlanLocked(basePlan1));
      assertTrue(isPlanLocked(basePlan2));
    }
  }

  @Nested
  class AnchorMergeTests{
    @Test
    void cantMergeCycle() throws SQLException{
      final int planId = merlinHelper.insertPlan(missionModelId);
      final int activityA = merlinHelper.insertActivity(planId);
      final int activityB = merlinHelper.insertActivity(planId);

      final int childPlan = duplicatePlan(planId, "Cycle Test Plan");

      // Plan chain: B -> A
      merlinHelper.setAnchor(activityA, true, activityB, planId);
      // ChildPlan chain: A -> B
      merlinHelper.setAnchor(activityB, true, activityA, childPlan);

      // Merge fails as it would establish B -> A -> B cycle
      final int mergeRQ = createMergeRequest(planId, childPlan);
      beginMerge(mergeRQ);

      final var ex = assertThrows(SQLException.class, () -> commitMerge(mergeRQ));
      assertTrue(ex.getMessage().contains("Cycle detected. Cannot apply changes."));
    }

    @Test
    void anchorMustBeInTargetPlanAtEndOfMerge() throws SQLException{
      // Can't merge in a version of an activity that is anchored to an activity that is deleted from the target plan.
      final int planId = merlinHelper.insertPlan(missionModelId);
      final int activityA = merlinHelper.insertActivity(planId);
      final int activityB = merlinHelper.insertActivity(planId);

      final int childPlan = duplicatePlan(planId, "Anchor Delete Test");
      merlinHelper.setAnchor(activityA, true, activityB, childPlan);

      merlinHelper.deleteActivityDirective(planId, activityA);

      final int mergeRQ = createMergeRequest(planId, childPlan);
      beginMerge(mergeRQ);

      final var ex = assertThrows(SQLException.class, () -> commitMerge(mergeRQ));
      assertTrue(ex.getMessage().contains("insert or update on table \"activity_directive\" violates foreign key constraint \"anchor_in_plan\""));
    }

    @Test
    void deleteSubtreeDoesNotImpactRelatedPlans() throws SQLException{
      final int planId = merlinHelper.insertPlan(missionModelId);
      final int activityAId = merlinHelper.insertActivity(planId);
      final int activityBId = merlinHelper.insertActivity(planId);
      merlinHelper.setAnchor(activityAId, true, activityBId, planId);
      final int childPlanId = duplicatePlan(planId, "Delete Chain Test");

      final Activity activityABefore = merlinHelper.getActivity(childPlanId, activityAId);
      final Activity activityBBefore = merlinHelper.getActivity(childPlanId, activityBId);

      try(final var statement = connection.createStatement()) {
        statement.execute(
            //language=sql
            """
             select hasura.delete_activity_by_pk_delete_subtree(%d, %d, '%s'::json)
             """.formatted(activityAId, planId, merlinHelper.admin.session()));
      }
      assertEquals(0, merlinHelper.getActivities(planId).size());
      assertEquals(2, merlinHelper.getActivities(childPlanId).size());
      assertActivityEquals(activityABefore, merlinHelper.getActivity(childPlanId, activityAId));
      assertActivityEquals(activityBBefore, merlinHelper.getActivity(childPlanId, activityBId));
    }

    @Test
    void deletePlanReanchorDoesNotImpactRelatedPlans() throws SQLException{
      final int planId = merlinHelper.insertPlan(missionModelId);
      final int activityAId = merlinHelper.insertActivity(planId);
      final int activityBId = merlinHelper.insertActivity(planId);
      merlinHelper.setAnchor(activityAId, true, activityBId, planId);
      final int childPlanId = duplicatePlan(planId, "Delete Chain Test");

      final Activity activityABefore = merlinHelper.getActivity(childPlanId, activityAId);
      final Activity activityBBefore = merlinHelper.getActivity(childPlanId, activityBId);

      try(final var statement = connection.createStatement()) {
        statement.execute(
            //language=sql
            """
             select hasura.delete_activity_by_pk_reanchor_plan_start(%d, %d, '%s'::json)
             """.formatted(activityAId, planId, merlinHelper.admin.session()));
      }
      assertEquals(1, merlinHelper.getActivities(planId).size());
      assertEquals(2, merlinHelper.getActivities(childPlanId).size());
      assertActivityEquals(activityABefore, merlinHelper.getActivity(childPlanId, activityAId));
      assertActivityEquals(activityBBefore, merlinHelper.getActivity(childPlanId, activityBId));
    }
    @Test
    void deleteActivityReanchorDoesNotImpactRelatedPlans() throws SQLException{
      final int planId = merlinHelper.insertPlan(missionModelId);
      final int activityAId = merlinHelper.insertActivity(planId);
      final int activityBId = merlinHelper.insertActivity(planId);
      final int activityCId = merlinHelper.insertActivity(planId);
      merlinHelper.setAnchor(activityAId, true, activityBId, planId);
      merlinHelper.setAnchor(activityCId, true, activityAId, planId);
      final int childPlanId = duplicatePlan(planId, "Delete Chain Test");

      final Activity activityABefore = merlinHelper.getActivity(childPlanId, activityAId);
      final Activity activityBBefore = merlinHelper.getActivity(childPlanId, activityBId);
      final Activity activityCBefore = merlinHelper.getActivity(childPlanId, activityCId);

      try(final var statement = connection.createStatement()) {
        statement.execute(
            //language=sql
            """
             select hasura.delete_activity_by_pk_reanchor_to_anchor(%d, %d, '%s'::json)
             """.formatted(activityAId, planId, merlinHelper.admin.session()));
      }
      assertEquals(2, merlinHelper.getActivities(planId).size());
      assertEquals(3, merlinHelper.getActivities(childPlanId).size());
      assertActivityEquals(activityABefore, merlinHelper.getActivity(childPlanId, activityAId));
      assertActivityEquals(activityBBefore, merlinHelper.getActivity(childPlanId, activityBId));
      assertActivityEquals(activityCBefore, merlinHelper.getActivity(childPlanId, activityCId));
    }
  }

  @Nested
  class PresetTests{
    private final gov.nasa.ammos.plandev.database.PresetTests presetTests = new gov.nasa.ammos.plandev.database.PresetTests();
    { presetTests.setConnection(helper);}

    // Activities added in branches keep their preset information when merged
    @Test
    void presetPersistsWithAdd() throws SQLException{
      merlinHelper.insertActivityType(missionModelId, "test-activity");
      final int planId = merlinHelper.insertPlan(missionModelId);
      final int branchId = duplicatePlan(planId, "Add Preset Branch");
      final int presetId = merlinHelper.insertPreset(missionModelId, "Demo Preset", "test-activity");
      final int activityId = merlinHelper.insertActivity(branchId);
      merlinHelper.assignPreset(presetId, activityId, branchId, merlinHelper.admin.session());

      // Merge
      final int mergeRQId = createMergeRequest(planId, branchId);
      beginMerge(mergeRQId);
      commitMerge(mergeRQId);

      // Assertions
      final var presetActivities = presetTests.getActivitiesWithPreset(presetId);
      assertEquals(2, presetActivities.size());
      assertEquals(presetId, presetTests.getPresetAssignedToActivity(activityId, planId).id());
      assertEquals(presetId, presetTests.getPresetAssignedToActivity(activityId, branchId).id());
    }

    // The preset set in the supplying activity persists
    @Test
    void presetPersistsWithModify() throws SQLException{
      merlinHelper.insertActivityType(missionModelId, "test-activity");
      final int planId = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(planId);
      final int branchId = duplicatePlan(planId, "Modify Preset Branch");
      final int presetId = merlinHelper.insertPreset(missionModelId, "Demo Preset", "test-activity", merlinHelper.admin.name(), "{\"destination\": \"Mars\"}");
      merlinHelper.assignPreset(presetId, activityId, branchId, merlinHelper.admin.session());

      // Merge
      final int mergeRQId = createMergeRequest(planId, branchId);
      beginMerge(mergeRQId);
      commitMerge(mergeRQId);

      // Assertions
      final var presetActivities = presetTests.getActivitiesWithPreset(presetId);
      assertEquals(2, presetActivities.size());
      assertEquals(presetId, presetTests.getPresetAssignedToActivity(activityId, planId).id());
      assertEquals(presetId, presetTests.getPresetAssignedToActivity(activityId, branchId).id());
    }

    // If the preset used in a snapshot is deleted during the merge, the activity does not have a preset after the merge.
    @Test
    void postMergeNoPresetIfPresetDeleted() throws SQLException{
      merlinHelper.insertActivityType(missionModelId, "test-activity");
      final int planId = merlinHelper.insertPlan(missionModelId);
      final int branchId = duplicatePlan(planId, "Delete Preset Branch");
      final int presetId = merlinHelper.insertPreset(missionModelId, "Demo Preset", "test-activity");
      final int activityId = merlinHelper.insertActivity(branchId);
      merlinHelper.assignPreset(presetId, activityId, branchId, merlinHelper.admin.session());

      // Merge
      final int mergeRQId = createMergeRequest(planId, branchId);
      beginMerge(mergeRQId);
      presetTests.deletePreset(presetId);
      commitMerge(mergeRQId);

      // Assertions
      final var presetActivities = presetTests.getActivitiesWithPreset(presetId);
      assertTrue(presetActivities.isEmpty());
      assertNull(presetTests.getPresetAssignedToActivity(activityId, planId));
      assertNull(presetTests.getPresetAssignedToActivity(activityId, branchId));
    }

    // Presets set in prior snapshots don't affect the merge
    @Test
    void presetOnlyPullsFromSourceSnapshot() throws SQLException {
      merlinHelper.insertActivityType(missionModelId, "test-activity");
      final int presetId = merlinHelper.insertPreset(missionModelId, "Demo Preset", "test-activity");

      // Create a manual snapshot with a preset
      final int planId = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(planId);
      merlinHelper.assignPreset(presetId, activityId, planId, merlinHelper.admin.session());
      createSnapshot(planId);

      // Remove preset from plan before branching
      merlinHelper.unassignPreset(presetId, activityId, planId);
      final int branchId = duplicatePlan(planId, "Delete Preset Branch");
      merlinHelper.updateActivityName("new name", activityId, branchId);

      // Merge
      final int mergeRQId = createMergeRequest(planId, branchId);
      beginMerge(mergeRQId);
      commitMerge(mergeRQId);

      // Assertions
      assertNull(presetTests.getPresetAssignedToActivity(activityId, planId));
      assertNull(presetTests.getPresetAssignedToActivity(activityId, branchId));
    }

    @Test
    void presetUnaffectedByUnrelatedSnapshot() throws SQLException {
      merlinHelper.insertActivityType(missionModelId, "test-activity");
      final int presetId = merlinHelper.insertPreset(missionModelId, "Demo Preset", "test-activity");

      // Create a snapshot of an unrelated plan with a preset set
      final int unrelatedPlanId = merlinHelper.insertPlan(missionModelId);
      final int unrelatedActivityId = merlinHelper.insertActivity(unrelatedPlanId);
      merlinHelper.assignPreset(presetId, unrelatedActivityId, unrelatedPlanId, merlinHelper.admin.session());
      createSnapshot(unrelatedPlanId);

      // Setup working plan
      final int planId = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(planId);
      final int branchId = duplicatePlan(planId, "Delete Preset Branch");
      merlinHelper.updateActivityName("new name", activityId, branchId);

      // Merge
      final int mergeRQId = createMergeRequest(planId, branchId);
      beginMerge(mergeRQId);
      commitMerge(mergeRQId);

      // Assertions
      assertNull(presetTests.getPresetAssignedToActivity(activityId, planId));
      assertNull(presetTests.getPresetAssignedToActivity(activityId, branchId));
      assertEquals(presetId, presetTests.getPresetAssignedToActivity(unrelatedActivityId, unrelatedPlanId).id());
    }
  }

  @Nested
  class TagsTests {
    private final gov.nasa.ammos.plandev.database.TagsTests tagsHelper = new gov.nasa.ammos.plandev.database.TagsTests();
    { tagsHelper.setConnection(helper);}

    @AfterEach
    void afterEach() throws SQLException {
      helper.clearSchema("tags");
    }

    // Checks that both activity directive and plan tags are copied
    @Test
    void duplicateCopiesTags() throws SQLException {
      final int planId = merlinHelper.insertPlan(missionModelId);
      final int activityCount = 200;
      final var activityIds = new HashSet<>();
      final int farmTagId = tagsHelper.insertTag("Farm", merlinHelper.admin.name());
      final int tractorTagId = tagsHelper.insertTag("Tractor", merlinHelper.admin.name());
      for (var i = 0; i < activityCount; i++) {
        final int activityId = merlinHelper.insertActivity(planId);
        activityIds.add(activityId);
        if(i % 3 == 0) {
          tagsHelper.assignTagToActivity(activityId, planId, farmTagId);
        }
        if(i % 3 == 1) {
          tagsHelper.assignTagToActivity(activityId, planId, tractorTagId);
        }
      }
      tagsHelper.assignTagToPlan(planId, farmTagId);

      final var planActivities = merlinHelper.getActivities(planId);
      final var planTags = tagsHelper.getTagsOnPlan(planId);

      final var childPlan = duplicatePlan(planId, "My new duplicated plan");
      final var childActivities = merlinHelper.getActivities(childPlan);
      final var childTags = tagsHelper.getTagsOnPlan(childPlan);

      // Assert Plan Tags were copied
      assertEquals(planTags, childTags);

      for (int i = 0; i < activityCount; ++i) {
        assertTrue(activityIds.contains(planActivities.get(i).activityId()));
        assertTrue(activityIds.contains(childActivities.get(i).activityId()));

        // Assert Activity Tags were copied
        assertEquals(planActivities.get(i).activityId(), childActivities.get(i).activityId());
        assertEquals(tagsHelper.getTagsOnActivity(planActivities.get(i).activityId(), planId),
                     tagsHelper.getTagsOnActivity(childActivities.get(i).activityId(), childPlan));

        activityIds.remove(planActivities.get(i).activityId());
      }
      assert activityIds.isEmpty();
    }

    @Test
    void snapshotCopiesTags() throws SQLException {
      final var planId = merlinHelper.insertPlan(missionModelId);
      final int activityCount = 200;
      final var activityIds = new HashSet<>();
      final int farmTagId = tagsHelper.insertTag("Farm", merlinHelper.admin.name());
      final int tractorTagId = tagsHelper.insertTag("Tractor", merlinHelper.admin.name());
      for (var i = 0; i < activityCount; i++) {
        final int activityId = merlinHelper.insertActivity(planId);
        activityIds.add(activityId);
        if (i % 3 == 0) {
          tagsHelper.assignTagToActivity(activityId, planId, farmTagId);
        }
        if (i % 3 == 1) {
          tagsHelper.assignTagToActivity(activityId, planId, tractorTagId);
        }
      }
      final var planActivities = merlinHelper.getActivities(planId);

      final var snapshotId = createSnapshot(planId);
      final var snapshotActivities = getSnapshotActivities(snapshotId);

      //assert the correct number of activities were copied
      assertFalse(planActivities.isEmpty());
      assertFalse(snapshotActivities.isEmpty());
      assertEquals(planActivities.size(), snapshotActivities.size());
      assertEquals(activityCount, planActivities.size());

      for (int i = 0; i < activityCount; ++i) {
        //assert that this activity exists
        assertTrue(activityIds.contains(planActivities.get(i).activityId()));
        assertTrue(activityIds.contains(snapshotActivities.get(i).activityId()));
        // validate tags were copied
        assertEquals(planActivities.get(i).activityId(), snapshotActivities.get(i).activityId());
        assertEquals(
            tagsHelper.getTagsOnActivity(planActivities.get(i).activityId(), planId),
            tagsHelper.getTagsOnActivitySnapshot(snapshotActivities.get(i).activityId(), snapshotId));
        activityIds.remove(planActivities.get(i).activityId());
      }
      assert activityIds.isEmpty();
    }

    @Test
    void tagsPersistWithAdd() throws SQLException {
      final int planId = merlinHelper.insertPlan(missionModelId);
      final int untaggedActivityId = merlinHelper.insertActivity(planId);
      final int branchId = duplicatePlan(planId, "Add Tag Branch");
      final int tagId = tagsHelper.insertTag("Farm", merlinHelper.admin.name());
      final int taggedActivityId = merlinHelper.insertActivity(branchId);
      tagsHelper.assignTagToActivity(taggedActivityId, branchId, tagId);

      // Merge
      final int mergeRQId = createMergeRequest(planId, branchId);
      beginMerge(mergeRQId);
      commitMerge(mergeRQId);

      // Assertions
      final var activities = merlinHelper.getActivities(planId);
      assertEquals(2, activities.size());
      assertEquals(new ArrayList<Tag>(), tagsHelper.getTagsOnActivity(untaggedActivityId, planId));
      final var expectedTags = new ArrayList<Tag>();
      expectedTags.add(new Tag(tagId, "Farm", null, "MerlinAdmin"));
      assertEquals(expectedTags, tagsHelper.getTagsOnActivity(taggedActivityId, planId));
    }

    // If the tags on an activity aren't updated but another part of the activity is, the tags should not change
    @Test
    void tagsPersistWithModify() throws SQLException {
      final int planId = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(planId);
      final int tagId = tagsHelper.insertTag("Farm", merlinHelper.admin.name());
      tagsHelper.assignTagToActivity(activityId, planId, tagId);
      final int branchId = duplicatePlan(planId, "Modify Tags Branch");
      merlinHelper.updateActivityName("New Name", activityId, branchId);

      // Merge
      final int mergeRQId = createMergeRequest(planId, branchId);
      beginMerge(mergeRQId);
      commitMerge(mergeRQId);

      // Assertions
      final var expectedTag = new ArrayList<Tag>();
      expectedTag.add(new Tag(tagId, "Farm", null, "MerlinAdmin"));
      assertEquals(expectedTag, tagsHelper.getTagsOnActivity(activityId, planId));
    }

    // If the tags on an activity are updated, the tags on the activity post-merge should reflect that
    @Test
    void tagsUpdatedWithModify() throws SQLException {
      final int farmTagId = tagsHelper.insertTag("Farm", merlinHelper.admin.name());
      final int tractorTagId = tagsHelper.insertTag("Tractor", merlinHelper.admin.name());
      final int barnTagId = tagsHelper.insertTag("Barn", merlinHelper.admin.name());

      final int planId = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(planId);
      tagsHelper.assignTagToActivity(activityId, planId, farmTagId);
      tagsHelper.assignTagToActivity(activityId, planId, tractorTagId);

      final int branchId = duplicatePlan(planId, "Modify Tags Branch");
      tagsHelper.assignTagToActivity(activityId, branchId, barnTagId);
      tagsHelper.removeTagFromActivity(activityId, branchId, tractorTagId);

      // Merge
      final int mergeRQId = createMergeRequest(planId, branchId);
      beginMerge(mergeRQId);
      commitMerge(mergeRQId);

      // Assertions
      final var tags = tagsHelper.getTagsOnActivity(activityId, planId);
      final var expectedTags = new ArrayList<Tag>();
      expectedTags.add(new Tag(farmTagId, "Farm", null, "MerlinAdmin"));
      expectedTags.add(new Tag(barnTagId, "Barn", null, "MerlinAdmin"));
      assertEquals(2, tags.size());
      assertEquals(expectedTags, tags);
    }

    // In these modify-delete conflicts, the "modify" option is always picked
    @Test
    void tagsPersistWithModifyDeleteConflict() throws SQLException {
      final int farmTagId = tagsHelper.insertTag("Farm", merlinHelper.admin.name());
      final int tractorTagId = tagsHelper.insertTag("Tractor", merlinHelper.admin.name());
      final int barnTagId = tagsHelper.insertTag("Barn", merlinHelper.admin.name());

      final int planId = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(planId);
      tagsHelper.assignTagToActivity(activityId, planId, farmTagId);
      final int branchId = duplicatePlan(planId, "Tags Modify Delete");

      tagsHelper.assignTagToActivity(activityId, planId, tractorTagId);
      tagsHelper.assignTagToActivity(activityId, planId, barnTagId);
      tagsHelper.removeTagFromActivity(activityId, planId, farmTagId);
      merlinHelper.deleteActivityDirective(branchId, activityId);

      final int mergeRQ = createMergeRequest(planId, branchId);
      beginMerge(mergeRQ);
      setResolution(mergeRQ, activityId, "receiving");
      commitMerge(mergeRQ);

      final var activities = merlinHelper.getActivities(planId);
      assertEquals(1, activities.size());
      final var expectedTags = new ArrayList<Tag>();
      expectedTags.add(new Tag(tractorTagId, "Tractor", null, "MerlinAdmin"));
      expectedTags.add(new Tag(barnTagId, "Barn", null, "MerlinAdmin"));

      assertEquals(expectedTags, tagsHelper.getTagsOnActivity(activityId, planId));
    }

    @Test
    void tagsPersistWithDeleteModifyConflict() throws SQLException {
      final int farmTagId = tagsHelper.insertTag("Farm", merlinHelper.admin.name());
      final int tractorTagId = tagsHelper.insertTag("Tractor", merlinHelper.admin.name());
      final int barnTagId = tagsHelper.insertTag("Barn", merlinHelper.admin.name());

      final int planId = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(planId);
      tagsHelper.assignTagToActivity(activityId, planId, farmTagId);
      final int branchId = duplicatePlan(planId, "Tags Modify Delete");

      tagsHelper.assignTagToActivity(activityId, branchId, tractorTagId);
      tagsHelper.assignTagToActivity(activityId, branchId, barnTagId);
      tagsHelper.removeTagFromActivity(activityId, branchId, farmTagId);
      merlinHelper.deleteActivityDirective(planId, activityId);

      final int mergeRQ = createMergeRequest(planId, branchId);
      beginMerge(mergeRQ);
      setResolution(mergeRQ, activityId, "supplying");
      commitMerge(mergeRQ);

      final var activities = merlinHelper.getActivities(planId);
      assertEquals(1, activities.size());
      final var expectedTags = new ArrayList<Tag>();
      expectedTags.add(new Tag(tractorTagId, "Tractor", null, "MerlinAdmin"));
      expectedTags.add(new Tag(barnTagId, "Barn", null, "MerlinAdmin"));

      assertEquals(expectedTags, tagsHelper.getTagsOnActivity(activityId, planId));
    }

    @Test
    void tagsPersistWithModifyModifyConflict() throws SQLException {
      final int farmTagId = tagsHelper.insertTag("Farm", merlinHelper.admin.name());
      final int tractorTagId = tagsHelper.insertTag("Tractor", merlinHelper.admin.name());
      final int barnTagId = tagsHelper.insertTag("Barn", merlinHelper.admin.name());

      final int planId = merlinHelper.insertPlan(missionModelId);
      final int sourceActivityId = merlinHelper.insertActivity(planId);
      final int targetActivityId = merlinHelper.insertActivity(planId);
      tagsHelper.assignTagToActivity(sourceActivityId, planId, farmTagId);
      tagsHelper.assignTagToActivity(targetActivityId, planId, farmTagId);
      final int branchId = duplicatePlan(planId, "Tags Modify Delete");

      tagsHelper.assignTagToActivity(sourceActivityId, planId, tractorTagId);
      tagsHelper.assignTagToActivity(sourceActivityId, branchId, barnTagId);

      tagsHelper.assignTagToActivity(targetActivityId, planId, tractorTagId);
      tagsHelper.removeTagFromActivity(targetActivityId, branchId, farmTagId);

      final int mergeRQ = createMergeRequest(planId, branchId);
      beginMerge(mergeRQ);
      setResolution(mergeRQ, sourceActivityId, "receiving");
      setResolution(mergeRQ, targetActivityId, "supplying");
      commitMerge(mergeRQ);

      final var activities = merlinHelper.getActivities(planId);
      assertEquals(2, activities.size());

      final var expectedSourceTags = new ArrayList<Tag>();
      expectedSourceTags.add(new Tag(farmTagId, "Farm", null, "MerlinAdmin"));
      expectedSourceTags.add(new Tag(tractorTagId, "Tractor", null, "MerlinAdmin"));

      final var expectedTargetTags = new ArrayList<Tag>();

      assertEquals(expectedSourceTags, tagsHelper.getTagsOnActivity(sourceActivityId, planId));
      assertEquals(expectedTargetTags, tagsHelper.getTagsOnActivity(targetActivityId, planId));
    }

    // If a tag is on an activity directive or snapshot directive involved in a merge, it may not be deleted
    @Test
    void tagsCannotBeDeletedMidMerge() throws SQLException {
      final int activityTagId = tagsHelper.insertTag("Farm", merlinHelper.admin.name());
      final int snapshotTagId = tagsHelper.insertTag("Tractor", merlinHelper.admin.name());
      final int unrelatedTagId = tagsHelper.insertTag("Mars", merlinHelper.admin.name());

      final int planId = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(planId);
      final int branchId = duplicatePlan(planId, "Tags Fail to Delete");

      tagsHelper.assignTagToActivity(activityId, planId, activityTagId);
      tagsHelper.assignTagToActivity(activityId, branchId, snapshotTagId);

      final int mergeRQ = createMergeRequest(planId, branchId);
      beginMerge(mergeRQ);

      final var exActivityTagDelete = assertThrows(SQLException.class, () -> tagsHelper.deleteTag(activityTagId));
      assertTrue(exActivityTagDelete.getMessage().contains("Plan "+planId +" is locked."));

      final var exSnapshotTagDelete = assertThrows(SQLException.class, () -> tagsHelper.deleteTag(snapshotTagId));
      assertTrue(exSnapshotTagDelete.getMessage().contains("Cannot delete. Snapshot is in use in an active merge review."));

      assertDoesNotThrow(()->tagsHelper.deleteTag(unrelatedTagId));

      unlockPlan(planId);
    }

    @Test
    void tagsCanBeDeletedIfSnapshotIsNotMidMerge() throws SQLException {
      final int tagId = tagsHelper.insertTag("Tractor", merlinHelper.admin.name());
      final int planId = merlinHelper.insertPlan(missionModelId);
      final int activityId = merlinHelper.insertActivity(planId);

      tagsHelper.assignTagToActivity(activityId, planId, tagId);
      createSnapshot(planId);
      tagsHelper.removeTagFromActivity(activityId,planId, tagId);

      // Tag is now only on the snapshot activity
      assertDoesNotThrow(()->tagsHelper.deleteTag(tagId));
    }

    // Tags do not get shuffled during merge
    // Multi-activity test
    @Test
    void tagsAreNotShuffledDuringMerge() throws SQLException {
      /*
      Activity Cases:
      0. Unchanged activity, no tag
      1. Unchanged activity, tag
      2. Modified activity, added tag (no tag)
      3. Modified activity, added tag (had tag)
      4. Modified activity, removed tag
      5. Deleted activity (no tag)
      6. Deleted activity (had tag)
      7. Added activity, no tag
      8. Added activity, tag
       */
      final int farmTagId = tagsHelper.insertTag("Farm", merlinHelper.admin.name());
      final Tag farmTag = new Tag(farmTagId, "Farm", null, "MerlinAdmin");
      final int tractorTagId = tagsHelper.insertTag("Tractor", merlinHelper.admin.name());
      final Tag tractorTag = new Tag(tractorTagId, "Tractor", null, "MerlinAdmin");
      final int barnTagId = tagsHelper.insertTag("Barn", merlinHelper.admin.name());
      final Tag barnTag = new Tag(barnTagId, "Barn", null, "MerlinAdmin");

      final int planId = merlinHelper.insertPlan(missionModelId);

      final int case0Id = merlinHelper.insertActivity(planId);
      final int case1Id = merlinHelper.insertActivity(planId);
      tagsHelper.assignTagToActivity(case1Id, planId, farmTagId);
      final int case2Id = merlinHelper.insertActivity(planId);
      final int case3Id = merlinHelper.insertActivity(planId);
      tagsHelper.assignTagToActivity(case3Id, planId, tractorTagId);
      final int case4Id = merlinHelper.insertActivity(planId);
      tagsHelper.assignTagToActivity(case4Id, planId, tractorTagId);
      final int case5Id = merlinHelper.insertActivity(planId);
      final int case6Id = merlinHelper.insertActivity(planId);
      tagsHelper.assignTagToActivity(case6Id, planId, barnTagId);

      final int branchId = duplicatePlan(planId, "MultiTags Test");
      final int case7Id = merlinHelper.insertActivity(branchId);
      final int case8Id = merlinHelper.insertActivity(branchId);
      tagsHelper.assignTagToActivity(case8Id, branchId, barnTagId);
      merlinHelper.deleteActivityDirective(branchId, case5Id);
      merlinHelper.deleteActivityDirective(branchId, case6Id);

      tagsHelper.assignTagToActivity(case2Id, planId, barnTagId);
      tagsHelper.assignTagToActivity(case3Id, branchId, barnTagId);
      tagsHelper.removeTagFromActivity(case4Id, planId, tractorTagId);

      final int mergeRQ = createMergeRequest(planId, branchId);
      beginMerge(mergeRQ);
      commitMerge(mergeRQ);

      final var activities = merlinHelper.getActivities(planId);
      activities.sort(Comparator.comparingInt(a -> a.activityId()));
      assertEquals(7, activities.size());

      assertEquals(case0Id, activities.get(0).activityId());
      assertTrue(tagsHelper.getTagsOnActivity(case0Id, planId).isEmpty());

      final var case1Tags = new ArrayList<Tag>();
      case1Tags.add(farmTag);
      assertEquals(case1Id, activities.get(1).activityId());
      assertEquals(case1Tags, tagsHelper.getTagsOnActivity(case1Id, planId));

      final var case2Tags = new ArrayList<Tag>();
      case2Tags.add(barnTag);
      assertEquals(case2Id, activities.get(2).activityId());
      assertEquals(case2Tags, tagsHelper.getTagsOnActivity(case2Id, planId));

      final var case3Tags = new ArrayList<Tag>();
      case3Tags.add(tractorTag);
      case3Tags.add(barnTag);
      assertEquals(case3Id, activities.get(3).activityId());
      assertEquals(case3Tags, tagsHelper.getTagsOnActivity(case3Id, planId));

      assertEquals(case4Id, activities.get(4).activityId());
      assertTrue(tagsHelper.getTagsOnActivity(case4Id, planId).isEmpty());

      assertEquals(case7Id, activities.get(5).activityId());
      assertTrue(tagsHelper.getTagsOnActivity(case7Id, planId).isEmpty());

      final var case8Tags = new ArrayList<Tag>();
      case8Tags.add(barnTag);
      assertEquals(case8Id, activities.get(6).activityId());
      assertEquals(case8Tags, tagsHelper.getTagsOnActivity(case8Id, planId));
    }
  }
}
