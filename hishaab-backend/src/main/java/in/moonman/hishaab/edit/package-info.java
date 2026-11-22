/**
 * Edit module (SPEC-042): the HTTP edit API. It combines {@code match} (kind, note, hide, split, merge) and
 * {@code categorise} (category, "always" rules); neither may depend on the other the other way round.
 */
@ApplicationModule(displayName = "Edit")
package in.moonman.hishaab.edit;

import org.springframework.modulith.ApplicationModule;
