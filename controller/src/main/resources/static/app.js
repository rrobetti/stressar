$(function () {
    let csrf;
    let editing = null;
    let loadGeneration = 0;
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
                const actions = $('<td>');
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
                    if (!window.confirm('Remove this machine definition?')) return;
                    $.ajax({url: '/api/machines/' + machine.id, method: 'DELETE', headers: {[csrf.headerName]: csrf.token}})
                        .done(function () { $('#discovery').addClass('d-none'); loadMachines(); }).fail(showError);
                }).appendTo(actions);
                row.append(actions).appendTo(table);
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
        $.ajax({
            url: '/api/machines' + (editing ? '/' + editing : ''),
            method: editing ? 'PUT' : 'POST',
            headers: {[csrf.headerName]: csrf.token},
            contentType: 'application/json',
            data: JSON.stringify(machine)
        }).done(function () { $('#discovery').addClass('d-none'); resetForm(); loadMachines(); }).fail(showError);
    });
    $.getJSON('/api/csrf').done(function (token) { csrf = token; loadMachines(); }).fail(showError);
});
