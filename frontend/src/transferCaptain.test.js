import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { renderRosterUI, transferCaptain } from './main.js';

function setupDom() {
    document.body.innerHTML = `
        <div id="env-mode-badge"></div>
        <div id="auth-box"></div>
        <div id="roster-header"></div>
        <div id="agents-grid"></div>
        <div id="hateoas-actions"></div>
        <div id="match-result-card"></div>
    `;
}

function createDraftRoster(withTransferLink = true) {
    const links = {
        self: { href: '/api/v1/rosters/r-101', method: 'GET' },
        add_agent: { href: '/api/v1/rosters/r-101/agents', method: 'POST' }
    };
    if (withTransferLink) {
        links.transfer_captain = { href: '/api/v1/rosters/r-101/captain', method: 'PUT' };
    }
    return {
        id: 'r-101',
        captainId: 'p-001',
        mapName: 'Ascent',
        status: 'DRAFT',
        members: [
            { slot: 1, playerId: 'p-001', playerTag: 'ProGamer#EUW', agentKey: 'jett', roleType: 'CAPTAIN' },
            { slot: 2, playerId: 'p-002', playerTag: 'Tactician#UA', agentKey: 'omen', roleType: 'PLAYER' }
        ],
        _links: links
    };
}

describe('Transfer Captain (HATEOAS + API handling)', () => {
    beforeEach(() => {
        setupDom();
        localStorage.clear();
        localStorage.setItem('jwt_token', 'jwt-token-for-ProGamer#EUW');
        localStorage.setItem('user_id', 'p-001');
        vi.restoreAllMocks();
    });

    afterEach(() => {
        vi.unstubAllGlobals();
    });

    it('renders Make Captain button ONLY for non-captain members when _links.transfer_captain is present', () => {
        renderRosterUI(createDraftRoster(true));

        const buttons = document.querySelectorAll('button[data-action="transfer-captain"]');
        expect(buttons.length).toBe(1);
        expect(buttons[0].dataset.playerId).toBe('p-002');
    });

    it('does NOT render Make Captain button when _links.transfer_captain is absent (Pure View)', () => {
        renderRosterUI(createDraftRoster(false));

        const buttons = document.querySelectorAll('button[data-action="transfer-captain"]');
        expect(buttons.length).toBe(0);
    });

    it('transfers captain (200 OK) and performs Re-GET to refresh _links', async () => {
        const updatedRoster = {
            id: 'r-101',
            captainId: 'p-002',
            mapName: 'Ascent',
            status: 'DRAFT',
            members: [
                { slot: 1, playerId: 'p-001', playerTag: 'ProGamer#EUW', agentKey: 'jett', roleType: 'PLAYER' },
                { slot: 2, playerId: 'p-002', playerTag: 'Tactician#UA', agentKey: 'omen', roleType: 'CAPTAIN' }
            ],
            _links: {
                self: { href: '/api/v1/rosters/r-101', method: 'GET' }
            }
        };

        const fetchMock = vi.fn()
            .mockResolvedValueOnce(new Response(null, { status: 200 }))
            .mockResolvedValueOnce(new Response(JSON.stringify(updatedRoster), {
                status: 200,
                headers: { 'Content-Type': 'application/json' }
            }));
        vi.stubGlobal('fetch', fetchMock);

        const result = await transferCaptain('p-002', createDraftRoster(true));

        expect(result).toEqual({ ok: true, status: 200 });
        expect(fetchMock).toHaveBeenCalledTimes(2);

        const [putUrl, putOptions] = fetchMock.mock.calls[0];
        expect(putUrl).toContain('/api/v1/rosters/r-101/captain');
        expect(putOptions.method).toBe('PUT');
        expect(JSON.parse(putOptions.body)).toEqual({ newCaptainId: 'p-002' });
        expect(putOptions.headers['Authorization']).toBe('Bearer jwt-token-for-ProGamer#EUW');

        const [getUrl] = fetchMock.mock.calls[1];
        expect(getUrl).toContain('/api/v1/rosters/r-101');

        expect(document.querySelectorAll('button[data-action="transfer-captain"]').length).toBe(0);
    });

    it('handles 400 Bad Request without triggering Re-GET', async () => {
        const fetchMock = vi.fn().mockResolvedValueOnce(
            new Response(
                JSON.stringify({ code: 'SELF_CAPTAIN_TRANSFER', message: 'newCaptainId must differ from current captain' }),
                { status: 400, headers: { 'Content-Type': 'application/json' } }
            )
        );
        vi.stubGlobal('fetch', fetchMock);

        const result = await transferCaptain('p-001', createDraftRoster(true));

        expect(result.ok).toBe(false);
        expect(result.status).toBe(400);
        expect(result.code).toBe('SELF_CAPTAIN_TRANSFER');
        expect(fetchMock).toHaveBeenCalledTimes(1);
        expect(document.getElementById('match-result-card').innerHTML).toContain('newCaptainId must differ');
    });

    it('handles 403 Forbidden without triggering Re-GET', async () => {
        const fetchMock = vi.fn().mockResolvedValueOnce(
            new Response(
                JSON.stringify({ code: 'FORBIDDEN_NOT_CAPTAIN', message: 'Only roster captain can perform this action' }),
                { status: 403, headers: { 'Content-Type': 'application/json' } }
            )
        );
        vi.stubGlobal('fetch', fetchMock);

        const result = await transferCaptain('p-002', createDraftRoster(true));

        expect(result.ok).toBe(false);
        expect(result.status).toBe(403);
        expect(result.code).toBe('FORBIDDEN_NOT_CAPTAIN');
        expect(fetchMock).toHaveBeenCalledTimes(1);
        expect(document.getElementById('match-result-card').innerHTML).toContain('Only roster captain');
    });

    it('handles 409 Conflict without triggering Re-GET', async () => {
        const fetchMock = vi.fn().mockResolvedValueOnce(
            new Response(
                JSON.stringify({ code: 'ROSTER_NOT_IN_DRAFT', message: 'Cannot transfer captain when roster status is LOCKED' }),
                { status: 409, headers: { 'Content-Type': 'application/json' } }
            )
        );
        vi.stubGlobal('fetch', fetchMock);

        const result = await transferCaptain('p-002', createDraftRoster(true));

        expect(result.ok).toBe(false);
        expect(result.status).toBe(409);
        expect(result.code).toBe('ROSTER_NOT_IN_DRAFT');
        expect(fetchMock).toHaveBeenCalledTimes(1);
        expect(document.getElementById('match-result-card').innerHTML).toContain('LOCKED');
    });
});