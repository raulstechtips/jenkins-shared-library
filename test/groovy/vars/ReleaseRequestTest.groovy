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
        causes = [[
            _class: 'org.jenkinsci.plugins.workflow.support.steps.build.BuildUpstreamCause',
            upstreamProject: 'Jobs/release',
            upstreamBuild: 7
        ]]
        requestedTypes = []
        binding.setVariable('env', [BRANCH_NAME: 'main', CHANGE_ID: null])
        binding.setVariable('params', [RELEASE_VERSION: '1.2.0', RELEASE_NOTES: 'Notes'])
        binding.getVariable('currentBuild').getBuildCauses = { String type = null ->
            requestedTypes << type
            // RunWrapper filters by exact class name, including for subclasses.
            type == null ? causes : causes.findAll { it._class == type }
        }
        helper.registerAllowedMethod('error', [String]) { String message -> throw new IllegalArgumentException(message) }
    }

    private Map request() {
        loadScript('vars/releaseRequest.groovy').call()
    }

    @Test
    void pipelineReleaseJobBuildOnMainReturnsVersionAndNotes() {
        assertEquals([version: '1.2.0', notes: 'Notes'], request())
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
        [
            [],
            [[_class: 'hudson.model.Cause$UserIdCause', userId: 'raul']],
            [[_class: 'org.jenkinsci.plugins.workflow.support.steps.build.BuildUpstreamCause',
                upstreamProject: 'Jobs/other']],
            [[_class: 'org.jenkinsci.plugins.workflow.support.steps.build.BuildUpstreamCause',
                upstreamProject: 'raulstechtips/argocd/main',
                upstreamCauses: [[upstreamProject: 'Jobs/release']]]]
        ].each { List value ->
            causes = value
            def failure = assertThrows(IllegalArgumentException) { request() }
            assertEquals('A release must be started from the platform-operations job Jobs/release.', failure.message)
        }
    }
}
