import { API_BASE_URL } from '../api';
import { supabase } from '../supabaseClient';

const AUTH_RETRY_DELAY_MS = 800;

async function fetchWithSession(url, options) {
    const { data: { session } } = await supabase.auth.getSession();
    const headers = { ...(options.headers || {}) };
    if (session?.access_token) {
        headers.Authorization = `Bearer ${session.access_token}`;
    }
    return fetch(url, { ...options, headers });
}

// Right after sign-in or a backend restart the server may not recognise the user yet (its
// allowlist is still loading), so the first requests of a page load can come back 401/403
// even though the user has access. Retrying once, a moment later, loads the team's data
// without the user having to refresh the page. A real "no access" answer is still returned
// after the retry.
async function authorizedFetch(url, options = {}) {
    const response = await fetchWithSession(url, options);
    if (response.status !== 401 && response.status !== 403) return response;
    await new Promise((resolve) => setTimeout(resolve, AUTH_RETRY_DELAY_MS));
    return fetchWithSession(url, options);
}

// ── SyncTrace: Traceability Mapping ─────────────────────────────────────────

export const getSmartGoals = async (teamCode) => {
    const params = new URLSearchParams();
    if (teamCode) params.set('teamCode', teamCode);
    const query = params.toString();
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/goals${query ? `?${query}` : ''}`);
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to fetch SMART goals.');
    return data;
};

export const getLatestMappingActivity = async (teamCode) => {
    const params = new URLSearchParams({ teamCode });
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/goals/activity?${params.toString()}`);
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to fetch mapping activity.');
    return data;
};

export const createSmartGoal = async (description, options = {}) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/goals`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
            description,
            goalKind: options.goalKind || 'SPECIFIC',
            parentGoalId: options.parentGoalId || null,
            teamCode: options.teamCode || null,
        }),
    });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to create goal.');
    return data;
};

export const updateSmartGoal = async (goalId, description) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/goals/${goalId}`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ description }),
    });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to update goal.');
    return data;
};

export const deleteSmartGoal = async (goalId) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/goals/${goalId}`, {
        method: 'DELETE',
    });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to delete goal.');
    return data;
};

export const getTraceComponents = async (docType, search, teamCode) => {
    const params = new URLSearchParams();
    if (docType) params.set('docType', docType);
    if (search) params.set('search', search);
    if (teamCode) params.set('teamCode', teamCode);
    const query = params.toString();
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/components${query ? `?${query}` : ''}`);
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to fetch components.');
    return data;
};

export const createTraceComponent = async (docType, name, content, artifactKind, codeName, imageData, teamCode) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/components`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
            docType, name, content, artifactKind,
            codeName: codeName || undefined,
            imageData: imageData || undefined,
            teamCode: teamCode || undefined,
        }),
    });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to create component.');
    return data;
};

export const renameTraceComponent = async (componentId, nameOrPayload) => {
    const payload = typeof nameOrPayload === 'string'
        ? { name: nameOrPayload }
        : nameOrPayload;
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/components/${componentId}`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload),
    });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to rename component.');
    return data;
};

export const deleteTraceComponent = async (componentId) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/components/${componentId}`, {
        method: 'DELETE',
    });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to delete component.');
    return data;
};

export const extractTraceComponents = async (historyId, sessionId) => {
    const query = sessionId ? `?sessionId=${encodeURIComponent(sessionId)}` : '';
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/components/extract${query}`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ historyId }),
    });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Extraction failed.');
    return data;
};

export const getGoalComponents = async (goalId) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/goals/${goalId}/components`);
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to fetch goal mappings.');
    return data;
};

export const getAllGoalComponents = async (teamCode) => {
    const query = teamCode ? `?teamCode=${encodeURIComponent(teamCode)}` : '';
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/goals/components${query}`);
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to fetch all goal components.');
    return data;
};

export const getTraceComponent = async (componentId) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/components/${componentId}`);
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to fetch component.');
    return data;
};

export const addGoalComponents = async (goalId, componentIds, stage) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/goals/${goalId}/components`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ componentIds, stage }),
    });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to add components.');
    return data;
};

// ── SyncTrace: Shared staged mapping workspace ────────────────────────────────
export const getStagedMappings = async (teamCode) => {
    const params = new URLSearchParams({ teamCode });
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/staged-mappings?${params.toString()}`);
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to load the mapping workspace.');
    return data;
};

export const addStagedMappings = async (teamCode, mappings) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/staged-mappings`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ teamCode, mappings }),
    });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to add mappings.');
    return data;
};

export const removeStagedMapping = async (teamCode, mappingId) => {
    const params = new URLSearchParams({ teamCode });
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/staged-mappings/${mappingId}?${params.toString()}`, {
        method: 'DELETE',
    });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to remove mapping.');
    return data;
};

export const syncStagedMappings = async (teamCode, stage) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/staged-mappings/sync`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ teamCode, stage }),
    });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to save mapping.');
    return data;
};

async function mappingSuggestionRequest(path, options = {}) {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/mapping-suggestions${path}`, {
        headers: { 'Content-Type': 'application/json' }, ...options,
    });
    const data = response.status === 204 ? null : await response.json();
    if (!response.ok) {
        const error = new Error(data?.error || 'Mapping suggestion request failed.');
        error.code = data?.code;
        throw error;
    }
    return data;
}

export const generateSuggestions = async (teamCode, stage, sessionId, repositoryId) => {
    const result = await mappingSuggestionRequest('/generate', {
        method: 'POST', body: JSON.stringify({ teamCode, stage, sessionId, repositoryId }),
    });
    return {
        suggestions: result.suggestions || [],
        partial: Boolean(result.partial),
        sourcesProcessed: result.sourcesProcessed || 0,
        sourcesTotal: result.sourcesTotal || 0,
    };
};
export const getSuggestions = (teamCode, stage) =>
    mappingSuggestionRequest(`?teamCode=${encodeURIComponent(teamCode)}&stage=${encodeURIComponent(stage)}`);
export const decideSuggestion = (teamCode, id, decision, targetIds) =>
    mappingSuggestionRequest(`/${id}?teamCode=${encodeURIComponent(teamCode)}`, {
        method: 'PATCH', body: JSON.stringify({ decision, targetIds }),
    });
export const acceptAllSuggestions = (teamCode, stage) =>
    mappingSuggestionRequest('/accept-all', { method: 'POST', body: JSON.stringify({ teamCode, stage }) });
export const discardSuggestions = (teamCode, stage) =>
    mappingSuggestionRequest('/discard', { method: 'POST', body: JSON.stringify({ teamCode, stage }) });

export const removeGoalComponent = async (goalId, componentId) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/goals/${goalId}/components/${componentId}`, {
        method: 'DELETE',
    });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to remove component.');
    return data;
};

// ── SyncTrace: Proposal Analysis ─────────────────────────────────────────────

export const extractSmartGoalsFromProposal = async (fileId, fileName, model, sessionId, teamCode, historyId) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/proposals/extract-goals`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ fileId, fileName, model, sessionId, teamCode: teamCode || null, historyId: historyId ?? null }),
    });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to extract SMART goals.');
    return data;
};

/** Saves the goal tree reviewed after extraction: [{ goalKind, description, children: [{ description }] }]. */
export const saveReviewedSmartGoals = async (teamCode, goals) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/proposals/save-goals`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ teamCode: teamCode || null, goals }),
    });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to save SMART goals.');
    return data;
};

// ── SyncTrace: Continuity Analysis ────────────────────────────────────────────

export const analyzeSourceCodeAlignment = async (teamCode, model, sessionId) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/continuity/align`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ teamCode, model, sessionId }),
    });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to analyze source code alignment.');
    return data;
};

// analysisRunId (optional) ties the two steps of one "Run analysis" together for metric M6.
export const detectContinuityGaps = async (teamCode, goalId, analysisRunId) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/continuity/detect-gaps`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ teamCode, goalId, analysisRunId }),
    });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to detect continuity gaps.');
    return data;
};

export const getContinuityFindings = async (teamCode) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/continuity/findings/${encodeURIComponent(teamCode)}`);
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to load continuity findings.');
    return data;
};

// T2: the team's SMART Goal coverage versions (one per Analyze run), oldest first.
export const getCoverageVersions = async (teamCode) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/continuity/coverage-versions/${encodeURIComponent(teamCode)}`);
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to load coverage versions.');
    return data;
};

// REQ-309: Confirm / Dismiss a continuity gap finding. Returns { findingId, review }.
export const reviewContinuityFinding = async (findingId, decision, reason) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/continuity/findings/${findingId}/review`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ decision, reason: reason || null }),
    });
    const data = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(data.error || 'Failed to save the review.');
    return data;
};

export const undoContinuityFindingReview = async (findingId) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/continuity/findings/${findingId}/review`, {
        method: 'DELETE',
    });
    const data = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(data.error || 'Failed to undo the review.');
    return data;
};

export const getContinuityAnalysisStatus = async (teamCode) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/continuity/analysis-status/${encodeURIComponent(teamCode)}`);
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to load continuity analysis status.');
    return data;
};

export const generateDiagnosticRecommendations = async (teamCode, model, sessionId, analysisRunId) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/continuity/recommendations`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ teamCode, model, sessionId, analysisRunId }),
    });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to generate recommendations.');
    return data;
};

export const getDiagnosticRecommendations = async (teamCode) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/continuity/recommendations/${encodeURIComponent(teamCode)}`);
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to load diagnostic recommendations.');
    return data;
};

export const getContinuitySummary = async (teamCode) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/continuity/summary/${encodeURIComponent(teamCode)}`);
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to load continuity summary.');
    return data;
};

// ── SyncTrace: GitHub Ingestion ───────────────────────────────────────────────

export const getLinkedGitHubRepositories = async (teamCode) => {
    const query = teamCode ? `?teamCode=${encodeURIComponent(teamCode)}` : '';
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/github/repositories${query}`);
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to fetch linked GitHub repositories.');
    return data;
};

export const linkGitHubRepository = async ({ teamCode, githubUrl, role = 'OTHER' }) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/github/repositories`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ teamCode, githubUrl, role }),
    });
    const data = await response.json().catch(() => ({}));
    if (!response.ok) {
        throw new Error(data.error || data.message || 'Failed to link GitHub repository.');
    }
    return data;
};

export const updateGitHubRepositoryRole = async ({ repositoryId, teamCode, role }) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/github/repositories/${repositoryId}`, {
        method: 'PATCH',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ teamCode, role }),
    });
    const data = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(data.error || 'Failed to update repository role.');
    return data;
};

export const getGitHubRepositoryImpact = async ({ repositoryId, teamCode }) => {
    const query = new URLSearchParams({ teamCode });
    const response = await authorizedFetch(
        `${API_BASE_URL}/synctrace/github/repositories/${repositoryId}/impact?${query.toString()}`,
    );
    const data = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(data.error || 'Failed to inspect repository impact.');
    return data;
};

export const unlinkGitHubRepository = async ({ repositoryId, teamCode }) => {
    const query = new URLSearchParams({ teamCode });
    const response = await authorizedFetch(
        `${API_BASE_URL}/synctrace/github/repositories/${repositoryId}?${query.toString()}`,
        { method: 'DELETE' },
    );
    const data = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(data.error || 'Failed to unlink repository.');
    return data;
};

export const ingestGitHubRepository = async ({ repositoryId, teamCode, githubUrl, sessionId, all = false }) => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/github/ingest`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ repositoryId, teamCode, githubUrl, sessionId, all }),
    });
    const data = await response.json().catch(() => ({}));
    if (!response.ok) {
        throw new Error(data.error || data.message || `GitHub ingestion failed (${response.status})`);
    }
    return data;
};

export const getTeamRepositories = async () => {
    const response = await authorizedFetch(`${API_BASE_URL}/synctrace/github/teams`);
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Failed to fetch team repositories.');
    return data;
};

export const ingestRepository = async ({ teamCode, githubUrl, sessionId }) => {
    return ingestGitHubRepository({ teamCode, githubUrl, sessionId });
};

// ── SyncTrace: Audit Export ─────────────────────────────────────────────────

export const exportAuditReport = async (teamCode, format = 'json') => {
    const response = await authorizedFetch(
        `${API_BASE_URL}/synctrace/audit/${encodeURIComponent(teamCode)}/export?format=${encodeURIComponent(format)}`,
    );
    if (!response.ok) {
        const data = await response.json().catch(() => ({}));
        throw new Error(data.error || 'Failed to export audit report.');
    }

    // The server renders every format (JSON, CSV with UTF-8 BOM, PDF); save it as-is.
    const blob = await response.blob();
    const url = window.URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `audit-report-${teamCode}.${format}`;
    document.body.appendChild(a);
    a.click();
    window.URL.revokeObjectURL(url);
    document.body.removeChild(a);
    return { success: true };
};

// ── SyncTrace: Validation Metrics (teacher only) ───────────────────────────

function validationQuery({ teamCodes = [], sessionId = null, from = null, to = null, format = null } = {}) {
    const params = new URLSearchParams();
    if (format) params.set('format', format);
    if (teamCodes.length > 0) params.set('teamCodes', teamCodes.join(','));
    if (sessionId) params.set('sessionId', String(sessionId));
    if (from) params.set('from', from);
    if (to) params.set('to', to);
    const qs = params.toString();
    return qs ? `?${qs}` : '';
}

// Reading validation metrics is developer-only (/api/dev/metrics); the heartbeats below record them.
async function validationJson(path, options = {}) {
    const response = await authorizedFetch(`${API_BASE_URL}/dev/metrics${path}`, options);
    if (response.status === 204) return null;
    const data = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(data.error || 'Validation metrics request failed.');
    return data;
}

/** { developer: boolean } for the signed-in account; never a 403. */
export const getMetricsAccess = () => validationJson('/access');

export const getValidationTeams = () => validationJson('/teams');

export const getValidationSummary = (filter) => validationJson(`/summary${validationQuery(filter)}`);

export const getValidationSessions = () => validationJson('/sessions');

export const createValidationSession = (session) => validationJson('/sessions', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(session),
});

export const deleteValidationSession = (id) => validationJson(`/sessions/${encodeURIComponent(id)}`, {
    method: 'DELETE',
});

/** Downloads the ZIP (summary.csv + raw CSVs) or the Excel workbook for the current filter. */
export const exportValidationMetrics = async (format, filter) => {
    const response = await authorizedFetch(
        `${API_BASE_URL}/dev/metrics/export${validationQuery({ ...filter, format })}`,
    );
    if (!response.ok) {
        const data = await response.json().catch(() => ({}));
        throw new Error(data.error || 'Failed to export validation metrics.');
    }
    const disposition = response.headers.get('Content-Disposition') || '';
    const match = disposition.match(/filename="?([^";]+)"?/i);
    const filename = match ? match[1] : `validation-metrics.${format}`;
    const blob = await response.blob();
    const url = window.URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    window.URL.revokeObjectURL(url);
    document.body.removeChild(a);
    return { filename };
};

/**
 * M4 heartbeat while a mapping stage is open. Fire-and-forget: it never retries, never shows
 * an error, and never delays the page. keepalive lets the final "hidden" beat leave even as
 * the page is closing.
 */
export const sendStageHeartbeat = async (teamCode, stage, state) => {
    try {
        await fetchWithSession(`${API_BASE_URL}/synctrace/validation/stage-heartbeat`, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ teamCode, stage, state }),
            keepalive: true,
        });
    } catch {
        // Metrics must never affect the mapping page.
    }
};

/**
 * REQ-407 teacher review session: `event` is 'beat' (with idleMs since the last interaction) or
 * 'end' (with a reason: left, team_switch, export, idle). Never throws and never delays the page;
 * keepalive lets the final beat leave while the page closes.
 */
export const sendReviewHeartbeat = async (teamCode, event, { idleMs = 0, reason } = {}) => {
    try {
        await fetchWithSession(`${API_BASE_URL}/synctrace/validation/review-heartbeat`, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ teamCode, event, idleMs: Math.round(idleMs), reason }),
            keepalive: true,
        });
    } catch {
        // Metrics must never affect the results page.
    }
};
