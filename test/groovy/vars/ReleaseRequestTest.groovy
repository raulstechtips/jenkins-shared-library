package vars

import com.lesfurets.jenkins.unit.BasePipelineTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.*

class ReleaseRequestTest extends BasePipelineTest {
    private List causes
    private List<String> requestedTypes

    @Override
    @BeforeEach
    void setUp() throws Exception {
        super.setUp()
        causes = [[upstreamProject: 'Jobs/release', upstreamBuild: 7]]
        requestedTypes = []
        binding.setVariable('env', [BRANCH_NAME: 'main', CHANGE_ID: null])
        binding.setVariable('params', [RELEASE_VERSION: '1.2.0', RELEASE_NOTES: 'Notes'])
        binding.getVariable('currentBuild').getBuildCauses = { String type ->
            requestedTypes << type
            causes
        }
        helper.registerAllowedMethod('error', [String]) { String message -> throw new IllegalArgumentException(message) }
    }

    private Map request() {
        loadScript('vars/releaseRequest.groovy').call()
    }

    @Test
    void releaseJobBuildOnMainReturnsVersionAndNotes() {
        assertEquals([version: '1.2.0', notes: 'Notes'], request())
        assertEquals(['hudson.model.Cause$UpstreamCause'], requestedTypes)
    }

    @Test
    void withoutVersionNothingIsCheckedAndNotesAreDropped() {
        binding.setVariable('params', [RELEASE_NOTES: 'Notes'])
        binding.setVariable('env', [BRANCH_NAME: 'feature/DEVSECOPS-1-x', CHANGE_ID: '5'])
        assertEquals([version: '', notes: ''], request())
        assertTrue(requestedTypes.isEmpty())
    }

    @Test
    void missingNotesAreEmpty() {
        binding.setVariable('params', [RELEASE_VERSION: '1.2.0'])
        assertEquals([version: '1.2.0', notes: ''], request())
    }

    @Test
    void branchAndPullRequestBuildsCannotRelease() {
        binding.getVariable('env').BRANCH_NAME = 'feature/DEVSECOPS-1-x'
        def failure = assertThrows(IllegalArgumentException) { request() }
        assertEquals('RELEASE_VERSION is only allowed on the main job.', failure.message)
        binding.setVariable('env', [BRANCH_NAME: 'main', CHANGE_ID: '5'])
        failure = assertThrows(IllegalArgumentException) { request() }
        assertEquals('RELEASE_VERSION is only allowed on the main job.', failure.message)
    }

    @Test
    void manualOrOtherUpstreamBuildsCannotRelease() {
        [[], [[upstreamProject: 'Jobs/other']], [[upstreamProject: 'raulstechtips/argocd/main']]].each { List value ->
            causes = value
            def failure = assertThrows(IllegalArgumentException) { request() }
            assertEquals('A release must be started from the platform-operations job Jobs/release.', failure.message)
        }
    }
}
