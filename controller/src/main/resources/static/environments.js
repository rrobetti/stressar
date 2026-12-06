$(function () {
    let csrf;
    let editing = null;
    let machines = [];
    let types = [];
    let imported = null;
    let importGeneration = 0;

    function showError(xhr) {
        $('#error').text((xhr.responseJSON && xhr.responseJSON.error) || ('Request failed (' + xhr.status + ').'))
            .removeClass('d-none');
    }

    function request(url, method, data) {
        return $.ajax({url: url, method: method, data: data, contentType: 'application/json',
            headers: {[csrf.headerName]: csrf.token}});
    }

    function option(select, value, label) {
        select.append($('<option>').val(value).text(label));
    }

    function assignmentRow(assignment) {
        const row = $('<div class="row g-2 align-items-center mb-2">');
        const id = $('<input class="form-control component-id" aria-label="Component ID" placeholder="Component ID" maxlength="64" required>').val(assignment.id);
        const type = $('<select class="form-select component-type" aria-label="Component type" required>');
        const machine = $('<select class="form-select component-machine" aria-label="Machine" required>');
        const version = $('<input class="form-control component-version" aria-label="Version" placeholder="Version (optional)" maxlength="80">').val(assignment.version || '');
        option(type, '', 'Select type');
        types.forEach(item => option(type, item.id, item.name));
        if (assignment.type && !types.some(item => item.id === assignment.type)) {
            option(type, assignment.type, assignment.type + ' (unavailable)');
        }
        type.val(assignment.type || '');
        option(machine, '', 'Select machine');
        machines.forEach(item => option(machine, item.id, item.name + ' (' + item.host + ')'));
        if (assignment.machineId && !machines.some(item => item.id === assignment.machineId)) {
            option(machine, assignment.machineId, assignment.machineId + ' (unavailable)');
        }
        machine.val(assignment.machineId || '');
        row.append($('<div class="col-md-2">').append(id), $('<div class="col-md-3">').append(type),
            $('<div class="col-md-3">').append(machine), $('<div class="col-md-2">').append(version),
            $('<div class="col-md-2">').append($('<button type="button" class="btn btn-outline-danger">Remove</button>')
                .on('click', function () { row.remove(); })));
        $('#assignments').append(row);
    }

    function linkRow(link) {
        const row = $('<div class="row g-2 align-items-center mb-2">');
        const from = $('<input class="form-control link-from" aria-label="Source component ID" placeholder="Source component ID" maxlength="64" required>').val(link.from);
        const to = $('<input class="form-control link-to" aria-label="Destination component ID" placeholder="Destination component ID" maxlength="64" required>').val(link.to);
        row.append($('<div class="col-md-3">').append(from), $('<div class="col-md-3">').append(to),
            $('<div class="col-md-2">').append($('<button type="button" class="btn btn-outline-danger">Remove</button>')
                .on('click', function () { row.remove(); })));
        $('#links').append(row);
    }

    function editor(document, id) {
        editing = id;
        $('#editor-title').text(id ? 'Edit environment' : 'New environment');
        $('#name').val(document.name || '');
        $('#description').val(document.description || '');
        $('#assignments, #links').empty();
        (document.components || []).forEach(assignmentRow);
        (document.links || []).forEach(linkRow);
    }

    function loadEnvironments() {
        $.getJSON('/api/environments').done(function (environments) {
            const table = $('#environments').empty();
            environments.forEach(function (environment) {
                const row = $('<tr>').append($('<td>').text(environment.name), $('<td>').text(environment.componentCount));
                const actions = $('<td>');
                function load(clone) {
                    $.getJSON('/api/environments/' + environment.id).done(function (document) {
                        if (clone) document.name += ' copy';
                        editor(document, clone ? null : environment.id);
                    }).fail(showError);
                }
                $('<button type="button" class="btn btn-sm btn-outline-primary me-1">Edit</button>').on('click', function () { load(false); }).appendTo(actions);
                $('<button type="button" class="btn btn-sm btn-outline-secondary me-1">Clone</button>').on('click', function () { load(true); }).appendTo(actions);
                $('<a class="btn btn-sm btn-outline-secondary me-1">JSON</a>')
                    .attr({href: '/api/environments/' + environment.id + '/portable', download: 'environment.json'}).appendTo(actions);
                $('<a class="btn btn-sm btn-outline-secondary me-1">YAML</a>')
                    .attr({href: '/api/environments/' + environment.id + '/portable.yaml', download: 'environment.yaml'}).appendTo(actions);
                $('<button type="button" class="btn btn-sm btn-outline-danger">Remove</button>').on('click', function () {
                    if (window.confirm('Remove this environment definition?')) {
                        request('/api/environments/' + environment.id, 'DELETE').done(function () {
                            if (editing === environment.id) editor({}, null);
                            loadEnvironments();
                        }).fail(showError);
                    }
                }).appendTo(actions);
                row.append(actions).appendTo(table);
            });
        }).fail(showError);
    }

    $('#new').on('click', function () { editor({}, null); });
    $('#add-assignment').on('click', function () { assignmentRow({}); });
    $('#add-link').on('click', function () { linkRow({}); });
    $('#environment-form').on('submit', function (event) {
        event.preventDefault();
        $('#error').addClass('d-none');
        const document = {schemaVersion: 1, name: $('#name').val(), description: $('#description').val(), components: [], links: []};
        $('#assignments > div').each(function () {
            const row = $(this);
            const assignment = {id: row.find('.component-id').val(), type: row.find('.component-type').val(),
                machineId: row.find('.component-machine').val()};
            const version = row.find('.component-version').val();
            if (version) assignment.version = version;
            document.components.push(assignment);
        });
        $('#links > div').each(function () {
            document.links.push({from: $(this).find('.link-from').val(), to: $(this).find('.link-to').val()});
        });
        request('/api/environments' + (editing ? '/' + editing : ''), editing ? 'PUT' : 'POST',
            JSON.stringify(document)).done(function () { editor({}, null); loadEnvironments(); }).fail(showError);
    });
    $('#import-file').on('change', function () {
        const file = this.files[0];
        this.value = '';
        const generation = ++importGeneration;
        imported = null;
        $('#import-form').addClass('d-none');
        $('#error').addClass('d-none');
        if (!file) return;
        if (file.size > 1048576) {
            $('#error').text('Environment exceeds 1 MiB.').removeClass('d-none');
            return;
        }
        $.ajax({url: '/api/environments/portable/validate', method: 'POST', data: file, processData: false,
            contentType: 'application/octet-stream', headers: {[csrf.headerName]: csrf.token}})
            .done(function (document) {
                if (generation !== importGeneration) return;
                imported = document;
                const container = $('#role-mappings').empty();
                document.machineRoles.forEach(function (role) {
                    const row = $('<div class="mb-2">');
                    const label = $('<label class="form-label">').text(role);
                    const select = $('<select class="form-select role-machine" required>').attr('aria-label', 'Machine for ' + role);
                    option(select, '', 'Select machine');
                    machines.forEach(item => option(select, item.id, item.name + ' (' + item.host + ')'));
                    row.data('role', role).append(label, select).appendTo(container);
                });
                $('#import-form').removeClass('d-none');
            }).fail(function (xhr) { if (generation === importGeneration) showError(xhr); });
    });
    $('#import-form').on('submit', function (event) {
        event.preventDefault();
        if (!imported) return;
        const generation = importGeneration;
        const button = $(this).find('button[type=submit]').prop('disabled', true);
        const mapping = Object.create(null);
        $('#role-mappings > div').each(function () {
            mapping[$(this).data('role')] = $(this).find('.role-machine').val();
        });
        request('/api/environments/portable/import', 'POST', JSON.stringify({document: imported, machines: mapping}))
            .done(function () {
                if (generation === importGeneration) {
                    imported = null;
                    $('#import-form').addClass('d-none');
                }
                loadEnvironments();
            }).fail(function (xhr) { if (generation === importGeneration) showError(xhr); })
            .always(function () { button.prop('disabled', false); });
    });
    $('#environment-form :input, #import-file').prop('disabled', true);
    $.when($.getJSON('/api/csrf'), $.getJSON('/api/machines'), $.getJSON('/api/components'))
        .done(function (token, inventory, catalogue) {
            csrf = token[0];
            machines = inventory[0];
            types = catalogue[0];
            $('#environment-form :input, #import-file').prop('disabled', false);
            loadEnvironments();
        }).fail(showError);
});
