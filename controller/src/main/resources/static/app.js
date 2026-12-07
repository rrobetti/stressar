$(function () {
    let csrf;
    let editing = null;
    let loadGeneration = 0;
    let credentialGeneration = 0;
    let credentialState = null;
    const error = $('#error');

    function showError(xhr) {
        const detail = xhr.responseJSON && xhr.responseJSON.error;
        error.text(detail || ('Request failed (' + xhr.status + '). Check the machine details and try again.')).removeClass('d-none');
    }

    function resetForm() {
        editing = null;
        $('#machine-form')[0].reset();
        $('#cancel').addClass('d-none');
    }

    function clearCredentialInputs() {
        $('#credential-secret, #credential-private-key').val('');
    }

    function closeCredentials() {
        credentialGeneration++;
        credentialState = null;
        clearCredentialInputs();
        $('#credential-section').addClass('d-none');
    }

    function loadCredentials(machine) {
        const generation = ++credentialGeneration;
        credentialState = null;
        clearCredentialInputs();
        $.getJSON('/api/machines/' + machine.id + '/credentials').done(function (state) {
            if (generation !== credentialGeneration) return;
            if (!Number.isSafeInteger(state.targetVersion) || !Number.isSafeInteger(state.credentialRevision)) {
                error.text('Credential versions are too large for this browser; use the API.').removeClass('d-none');
                return;
            }
            credentialState = {machine: machine, targetVersion: state.targetVersion, revision: state.credentialRevision};
            $('#credential-title').text('Credentials: ' + machine.name + ' (' + state.sshUsername + '@'
                + state.host + ':' + state.sshPort + ')');
            $('#credential-status').text('Vault key status: ' + state.keyStatus);
            $('#credential-section button').prop('disabled', false);
            $('#credential-save').prop('disabled', state.keyStatus !== 'READY');
            const list = $('#credential-list').empty();
            state.kinds.forEach(function (kind) {
                const item = $('<li>').append(document.createTextNode(kind + ' '));
                $('<button type="button" class="btn btn-sm btn-outline-danger">Delete</button>').on('click', function () {
                    if (!credentialState || !window.confirm('Delete stored ' + kind + '?')) return;
                    const current = credentialState;
                    const currentGeneration = credentialGeneration;
                    $('#credential-section button').not('#credential-close').prop('disabled', true);
                    $.ajax({url: '/api/machines/' + current.machine.id + '/credentials/' + kind,
                        method: 'DELETE', headers: {[csrf.headerName]: csrf.token},
                        data: {targetVersion: current.targetVersion, expectedRevision: current.revision}})
                        .done(function () {
                            if (currentGeneration === credentialGeneration) loadCredentials(current.machine);
                        }).fail(function (xhr) {
                            if (currentGeneration === credentialGeneration) { showError(xhr); loadCredentials(current.machine); }
                        }).always(function () {
                            if (currentGeneration === credentialGeneration) $('#credential-section button').prop('disabled', false);
                        });
                }).appendTo(item);
                item.appendTo(list);
            });
            $('#credential-close').prop('disabled', false);
            $('#credential-section').removeClass('d-none');
        }).fail(function (xhr) {
            if (generation === credentialGeneration) { closeCredentials(); showError(xhr); }
        });
    }

    $('#credential-kind').on('change', function () {
        clearCredentialInputs();
        const privateKey = $(this).val() === 'SSH_PRIVATE_KEY';
        $('#credential-secret, #credential-secret-label').toggleClass('d-none', privateKey);
        $('#credential-private-key').toggleClass('d-none', !privateKey);
    });
    $('#credential-close').on('click', closeCredentials);
    $('#credential-form').on('submit', function (event) {
        event.preventDefault();
        if (!credentialState) return;
        const current = credentialState;
        const generation = credentialGeneration;
        const kind = $('#credential-kind').val();
        const secret = kind === 'SSH_PRIVATE_KEY' ? $('#credential-private-key').val() : $('#credential-secret').val();
        if (!secret) {
            error.text('Credential must not be empty.').removeClass('d-none');
            return;
        }
        const body = JSON.stringify({secret: secret, targetVersion: current.targetVersion, expectedRevision: current.revision});
        clearCredentialInputs();
        $('#credential-section button').not('#credential-close').prop('disabled', true);
        $.ajax({url: '/api/machines/' + current.machine.id + '/credentials/' + kind, method: 'PUT',
            headers: {[csrf.headerName]: csrf.token}, contentType: 'application/json', data: body})
            .done(function () { if (generation === credentialGeneration) loadCredentials(current.machine); })
            .fail(function (xhr) {
                if (generation === credentialGeneration) { showError(xhr); loadCredentials(current.machine); }
            }).always(function () {
                if (generation === credentialGeneration) $('#credential-section button').prop('disabled', false);
            });
    });

    function renderDiscovery(machine, result, capturedAt) {
        const fields = [['OS', 'os'], ['Kernel', 'kernel'], ['Architecture', 'architecture'],
            ['CPU cores', 'cpuCores'], ['Total memory (KiB)', 'totalMemoryKiB'],
            ['Available memory (KiB)', 'availableMemoryKiB'], ['Root disk total (KiB)', 'diskTotalKiB'],
            ['Root disk available (KiB)', 'diskAvailableKiB'], ['Interfaces', 'networkInterfaces'],
            ['Java', 'java'], ['Docker', 'docker'], ['Time synchronized', 'timeSynchronized']];
        $('#discovery-title').text('Discovery: ' + machine.name + (capturedAt ? ' (' + capturedAt + ')' : ''));
        const details = $('#discovery-details').empty();
        fields.forEach(function (field) {
            details.append($('<dt class="col-sm-4">').text(field[0]));
            details.append($('<dd class="col-sm-8">').text(result[field[1]]));
        });
        $('#discovery').removeClass('d-none');
    }

    function loadMachines() {
        const generation = ++loadGeneration;
        $.when($.getJSON('/api/machines'), $.getJSON('/api/machine-reservations')).done(function (inventory, reservations) {
            if (generation !== loadGeneration) return;
            const machines = inventory[0];
            const byMachine = new Map(reservations[0].map(reservation => [reservation.machineId, reservation]));
            const table = $('#machines').empty();
            machines.forEach(function (machine) {
                const row = $('<tr>');
                [machine.name, machine.host, machine.sshPort, machine.sshUsername,
                    machine.labels.join(', '), machine.groups.join(', ')].forEach(function (value) {
                    row.append($('<td>').text(value));
                });
                const reservation = byMachine.get(machine.id);
                row.append($('<td>').text(reservation
                    ? 'Reserved by ' + reservation.actor + ': ' + reservation.purpose + ' (' + reservation.createdAt + ')'
                    : 'Unreserved'));
                const actions = $('<div class="d-flex flex-wrap gap-1">');
                if (reservation) {
                    $('<button type="button" class="btn btn-sm btn-outline-warning me-1">Release</button>').on('click', function () {
                        if (!window.confirm('Release this machine reservation?')) return;
                        const button = $(this).prop('disabled', true);
                        error.addClass('d-none');
                        $.ajax({url: '/api/machines/' + machine.id + '/reservations/' + reservation.id,
                            method: 'DELETE', headers: {[csrf.headerName]: csrf.token}})
                            .done(loadMachines).fail(function (xhr) {
                                showError(xhr);
                                if (xhr.status === 404) loadMachines();
                            }).always(function () { button.prop('disabled', false); });
                    }).appendTo(actions);
                } else {
                    $('<button type="button" class="btn btn-sm btn-outline-warning me-1">Reserve</button>').on('click', function () {
                        const purpose = window.prompt('Reservation purpose (no secrets):');
                        if (purpose === null) return;
                        if (!purpose.trim() || purpose.length > 120) {
                            error.text('Reservation purpose must contain 1-120 characters.').removeClass('d-none');
                            return;
                        }
                        const button = $(this).prop('disabled', true);
                        error.addClass('d-none');
                        $.ajax({url: '/api/machines/' + machine.id + '/reservations', method: 'POST',
                            headers: {[csrf.headerName]: csrf.token}, contentType: 'application/json',
                            data: JSON.stringify({purpose: purpose})})
                            .done(loadMachines).fail(function (xhr) {
                                showError(xhr);
                                if (xhr.status === 409 || xhr.status === 404) loadMachines();
                            }).always(function () { button.prop('disabled', false); });
                    }).appendTo(actions);
                }
                $('<button type="button" class="btn btn-sm btn-outline-success me-1">Test SSH</button>').on('click', function () {
                    const button = $(this).prop('disabled', true);
                    error.addClass('d-none');
                    $('#notice').addClass('d-none');
                    $.ajax({url: '/api/machines/' + machine.id + '/connectivity', method: 'POST',
                        headers: {[csrf.headerName]: csrf.token}})
                        .done(function () { $('#notice').text('SSH connection succeeded for ' + machine.name).removeClass('d-none'); })
                        .fail(showError).always(function () { button.prop('disabled', false); });
                }).appendTo(actions);
                $('<button type="button" class="btn btn-sm btn-outline-success me-1">Check sudo</button>').on('click', function () {
                    const button = $(this).prop('disabled', true);
                    error.addClass('d-none');
                    $('#notice').addClass('d-none');
                    $.ajax({url: '/api/machines/' + machine.id + '/privileges', method: 'POST',
                        headers: {[csrf.headerName]: csrf.token}})
                        .done(function (result) {
                            const descriptions = {
                                ROOT: 'SSH user is root',
                                SUDO_NOT_FOUND: 'sudo was not found on standard system paths',
                                SUDO_TRUE_ALLOWED: 'sudo -n /usr/bin/true succeeded',
                                SUDO_TRUE_FAILED: 'sudo -n /usr/bin/true failed (it may require a password or be disallowed)'
                            };
                            const description = descriptions[result.status] || 'Unknown privilege-check result';
                            $('#notice').text(machine.name + ': ' + description + ' (' + result.sshUsername + '@'
                                + result.host + ':' + result.sshPort + '). Other commands were not checked.')
                                .removeClass('d-none');
                        }).fail(showError).always(function () { button.prop('disabled', false); });
                }).appendTo(actions);
                $('<button type="button" class="btn btn-sm btn-outline-info me-1">Discover</button>').on('click', function () {
                    const button = $(this).prop('disabled', true);
                    error.addClass('d-none');
                    $('#notice, #discovery').addClass('d-none');
                    $.ajax({url: '/api/machines/' + machine.id + '/discovery', method: 'POST',
                        headers: {[csrf.headerName]: csrf.token}})
                        .done(function (result) {
                            renderDiscovery(machine, result);
                        }).fail(showError).always(function () { button.prop('disabled', false); });
                }).appendTo(actions);
                $('<button type="button" class="btn btn-sm btn-outline-info me-1">View saved</button>').on('click', function () {
                    error.addClass('d-none');
                    $('#notice, #discovery').addClass('d-none');
                    $.getJSON('/api/machines/' + machine.id + '/discovery')
                        .done(function (result) { renderDiscovery(machine, result.details, result.capturedAt); })
                        .fail(showError);
                }).appendTo(actions);
                $('<button type="button" class="btn btn-sm btn-outline-primary me-1">Edit</button>').on('click', function () {
                    editing = machine.id;
                    $('#name').val(machine.name);
                    $('#host').val(machine.host);
                    $('#port').val(machine.sshPort);
                    $('#username').val(machine.sshUsername);
                    $('#labels').val(machine.labels.join(', '));
                    $('#groups').val(machine.groups.join(', '));
                    $('#cancel').removeClass('d-none');
                }).appendTo(actions);
                $('<button type="button" class="btn btn-sm btn-outline-secondary me-1">Credentials</button>').on('click', function () {
                    error.addClass('d-none');
                    loadCredentials(machine);
                }).appendTo(actions);
                $('<button type="button" class="btn btn-sm btn-outline-secondary me-1">Clone</button>').on('click', function () {
                    editing = null;
                    $('#name').val(machine.name + ' copy');
                    $('#host').val(machine.host);
                    $('#port').val(machine.sshPort);
                    $('#username').val(machine.sshUsername);
                    $('#labels').val(machine.labels.join(', '));
                    $('#groups').val(machine.groups.join(', '));
                    $('#cancel').removeClass('d-none');
                }).appendTo(actions);
                $('<button type="button" class="btn btn-sm btn-outline-danger">Remove</button>').on('click', function () {
                    if (!window.confirm('Remove this machine definition and its stored credentials?')) return;
                    $.ajax({url: '/api/machines/' + machine.id, method: 'DELETE', headers: {[csrf.headerName]: csrf.token}})
                        .done(function () {
                            if (credentialState && credentialState.machine.id === machine.id) closeCredentials();
                            $('#discovery').addClass('d-none'); loadMachines();
                        }).fail(showError);
                }).appendTo(actions);
                row.append($('<td>').append(actions)).appendTo(table);
            });
        }).fail(function (xhr) { if (generation === loadGeneration) showError(xhr); });
    }

    $('#cancel').on('click', resetForm);
    $('#logout').on('click', function () {
        $.ajax({url: '/logout', method: 'POST', headers: {[csrf.headerName]: csrf.token}})
            .done(function () { window.location.assign('/login?logout'); }).fail(showError);
    });
    $('#machine-form').on('submit', function (event) {
        event.preventDefault();
        error.addClass('d-none');
        const parseTags = value => value.split(',').map(tag => tag.trim()).filter(Boolean);
        const machine = {name: $('#name').val(), host: $('#host').val(),
            sshPort: Number($('#port').val()), sshUsername: $('#username').val(),
            labels: parseTags($('#labels').val()), groups: parseTags($('#groups').val())};
        const editingId = editing;
        $.ajax({
            url: '/api/machines' + (editing ? '/' + editing : ''),
            method: editing ? 'PUT' : 'POST',
            headers: {[csrf.headerName]: csrf.token},
            contentType: 'application/json',
            data: JSON.stringify(machine)
        }).done(function () {
            if (credentialState && credentialState.machine.id === editingId) closeCredentials();
            $('#discovery').addClass('d-none'); resetForm(); loadMachines();
        }).fail(showError);
    });
    $.getJSON('/api/csrf').done(function (token) { csrf = token; loadMachines(); }).fail(showError);
});
