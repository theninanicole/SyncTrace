package com.ieee.evaluator.synctrace.service;

import com.ieee.evaluator.security.AuthenticatedUser;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

@Service
public class SyncTraceAccessGuard {

    public static class AccessDeniedException extends RuntimeException {
        public AccessDeniedException(String message) {
            super(message);
        }
    }

    /** Lower-cased emails allowed into the developer-only Metrics page (synctrace.developer-emails). */
    private Set<String> developerEmails = Set.of();

    @Value("${synctrace.developer-emails:}")
    public void setDeveloperEmails(String csv) {
        Set<String> emails = new HashSet<>();
        if (csv != null) {
            for (String part : csv.split(",")) {
                String email = part.trim().toLowerCase(Locale.ROOT);
                if (!email.isEmpty()) emails.add(email);
            }
        }
        developerEmails = Set.copyOf(emails);
    }

    private AuthenticatedUser currentUser() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof AuthenticatedUser user)) {
            throw new AccessDeniedException("No authenticated SyncTrace user in context.");
        }
        return user;
    }

    public boolean isStudent() {
        return currentUser().isStudent();
    }

    public String currentUserEmail() {
        return currentUser().email();
    }

    /** The Supabase user id of the caller, or null when the token carried none. */
    public String currentUserId() {
        return currentUser().userId();
    }

    /** Teacher-only endpoints call this first; others get a 403. */
    public void requireTeacher() {
        if (!currentUser().isTeacher()) {
            throw new AccessDeniedException("Only teachers can do this.");
        }
    }

    /**
     * Whether the signed-in account is a SyncTrace developer: its email is on the
     * synctrace.developer-emails list (SYNCTRACE_DEVELOPER_EMAILS). Role doesn't matter.
     */
    public boolean isDeveloper() {
        String email = currentUser().email();
        return email != null && developerEmails.contains(email.trim().toLowerCase(Locale.ROOT));
    }

    /** Developer-only endpoints (validation metrics) call this first; everyone else gets a 403. */
    public void requireDeveloper() {
        if (!isDeveloper()) {
            throw new AccessDeniedException("Validation metrics are only available to SyncTrace developers.");
        }
    }

    public String resolveEffectiveTeamCode(String requestedTeamCode) {
        AuthenticatedUser user = currentUser();

        if (user.isTeacher()) {
            return requestedTeamCode;
        }

        if (user.isStudent()) {
            if (user.groupCode() == null || user.groupCode().isBlank() || "N/A".equalsIgnoreCase(user.groupCode())) {
                throw new AccessDeniedException("No team is on file for this student.");
            }
            return user.groupCode();
        }

        throw new AccessDeniedException("Unrecognized role.");
    }
}
