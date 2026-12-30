package dev.raulstechtips.jenkins.helpers

import com.cloudbees.groovy.cps.NonCPS

/**
 * Builds the shell commands that check out one commit of the workspace into a separate directory.
 * Source scanners use it so that they read only committed files, not build output such as .next.
 */
class SourceCheckout implements Serializable {
    /**
     * Returns commands to run from the workspace root.
     *
     * They fetch from the workspace, so no remote or credentials go into the new repository, and
     * they do not change the workspace.
     *
     * @param directory the directory to create the checkout in
     * @param revision the commit to check out, or HEAD for the commit of the workspace
     * @param extraRefspec one more refspec to fetch, for example the PR base, or null
     * @return the commands, one on each line
     */
    @NonCPS
    static String commands(String directory, String revision, String extraRefspec = null) {
        String target = ShellQuote.quote(directory)
        return 'git init -q ' + target + '\n' +
            'git -C ' + target + ' fetch --quiet --no-tags --no-recurse-submodules "$PWD" ' +
            ShellQuote.quote(revision) + (extraRefspec ? ' ' + ShellQuote.quote(extraRefspec) : '') + '\n' +
            // The first fetched ref is the revision to scan.
            'git -C ' + target + ' -c core.hooksPath=/dev/null checkout --quiet --detach FETCH_HEAD\n'
    }
}
