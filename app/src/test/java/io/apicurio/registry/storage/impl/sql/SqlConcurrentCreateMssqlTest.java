package io.apicurio.registry.storage.impl.sql;

import io.apicurio.registry.storage.util.MssqlTestProfile;
import io.apicurio.registry.utils.tests.ApicurioTestTags;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import jakarta.enterprise.inject.Typed;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.util.List;

@QuarkusTest
@Tag(ApicurioTestTags.SLOW)
@TestProfile(MssqlTestProfile.class)
@Typed(SqlConcurrentCreateMssqlTest.class)
@DisabledOnOs(OS.MAC)
public class SqlConcurrentCreateMssqlTest extends SqlConcurrentCreateTest {

    // PROBE ONLY: prints the deadlock graphs recorded by the system_health session.
    private static final String DEADLOCK_GRAPHS = "SELECT CAST(x.xed.query('.') AS NVARCHAR(MAX)) FROM ("
            + "SELECT CAST(st.target_data AS XML) AS td FROM sys.dm_xe_session_targets st "
            + "JOIN sys.dm_xe_sessions s ON s.address = st.event_session_address "
            + "WHERE s.name = 'system_health' AND st.target_name = 'ring_buffer') t "
            + "CROSS APPLY t.td.nodes('RingBufferTarget/event[@name=\"xml_deadlock_report\"]/data/value/deadlock') "
            + "AS x(xed)";

    private static int printed = 0;

    @Inject
    HandleFactory handles;

    @AfterEach
    void printDeadlockGraphs(TestInfo info) {
        try {
            List<String> graphs = handles.withHandleNoException(handle -> {
                return handle.createQuery(DEADLOCK_GRAPHS).mapTo(String.class).list();
            });
            System.out.println("PROBE " + info.getDisplayName() + ": " + graphs.size() + " deadlock graphs");
            for (int i = printed; i < graphs.size() && i < printed + 6; i++) {
                System.out.println("PROBE-GRAPH " + graphs.get(i).replace('\n', ' '));
            }
            printed = graphs.size();
        } catch (RuntimeException e) {
            System.out.println("PROBE could not read deadlock graphs: " + e);
        }
    }
}
