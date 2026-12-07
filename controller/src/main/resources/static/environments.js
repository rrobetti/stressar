$(function () {
    let csrf;
    let editing = null;
    let machines = [];
    let types = [];
    let imported = null;
    let importGeneration = 0;
    let previewGeneration = 0;
    let topologyTimer;
    const topology = window.echarts ? window.echarts.init(document.getElementById('topology')) : null;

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

    function scheduleTopology() {
        window.clearTimeout(topologyTimer);
        topologyTimer = window.setTimeout(renderTopology, 100);
    }

    function renderTopology() {
        const nodes = [];
        const identifiers = new Map();
        const text = $('#topology-text').empty();
        $('#assignments > div').each(function (index) {
            const row = $(this);
            const id = row.find('.component-id').val();
            const type = row.find('.component-type option:selected').text();
            const machine = row.find('.component-machine option:selected').text();
            const label = (id || '(unnamed)') + '\n' + type + '\n' + machine;
            nodes.push({id: 'node-' + index, name: label, symbolSize: 45});
            if (id) {
                if (!identifiers.has(id)) identifiers.set(id, []);
                identifiers.get(id).push('node-' + index);
            }
            text.append($('<li>').text('Component ' + (id || '(unnamed)') + ': ' + type + '; ' + machine));
        });
        const edges = [];
        const seenEdges = new Set();
        let omitted = false;
        $('#links > div').each(function () {
            const from = $(this).find('.link-from').val();
            const to = $(this).find('.link-to').val();
            text.append($('<li>').text('Link: ' + (from || '(unset)') + ' -> ' + (to || '(unset)')));
            if (from && to && from !== to && identifiers.has(from) && identifiers.has(to)
                    && identifiers.get(from).length === 1 && identifiers.get(to).length === 1) {
                const source = identifiers.get(from)[0];
                const target = identifiers.get(to)[0];
                const key = source + ':' + target;
                if (seenEdges.has(key)) omitted = true;
                else {
                    seenEdges.add(key);
                    edges.push({source: source, target: target});
                }
            } else {
                omitted = true;
            }
        });
        const duplicate = Array.from(identifiers.values()).some(ids => ids.length > 1);
        let warning = '';
        if (!topology) warning = 'Topology chart unavailable; the text alternative and editor remain usable.';
        else if (duplicate || omitted) warning = 'Incomplete, ambiguous or invalid links are omitted from the chart. Fix duplicate component IDs and links before saving.';
        $('#topology-warning').text(warning).toggleClass('d-none', !warning);
        if (topology) {
            topology.setOption({animation: false, tooltip: {show: false}, series: [{
                type: 'graph', layout: 'circular', roam: true, draggable: true, data: nodes, links: edges,
                edgeSymbol: ['none', 'arrow'], edgeSymbolSize: 10,
                label: {show: true, position: 'bottom'}, lineStyle: {width: 2, opacity: 0.8}
            }]}, true);
        }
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
                .on('click', function () { row.remove(); scheduleTopology(); })));
        $('#assignments').append(row);
        scheduleTopology();
    }

    function linkRow(link) {
        const row = $('<div class="row g-2 align-items-center mb-2">');
        const from = $('<input class="form-control link-from" aria-label="Source component ID" placeholder="Source component ID" maxlength="64" required>').val(link.from);
        const to = $('<input class="form-control link-to" aria-label="Destination component ID" placeholder="Destination component ID" maxlength="64" required>').val(link.to);
        row.append($('<div class="col-md-3">').append(from), $('<div class="col-md-3">').append(to),
            $('<div class="col-md-2">').append($('<button type="button" class="btn btn-outline-danger">Remove</button>')
                .on('click', function () { row.remove(); scheduleTopology(); })));
        $('#links').append(row);
        scheduleTopology();
    }

    function editor(document, id) {
        editing = id;
        $('#editor-title').text(id ? 'Edit environment' : 'New environment');
        $('#name').val(document.name || '');
        $('#description').val(document.description || '');
        $('#assignments, #links').empty();
        (document.components || []).forEach(assignmentRow);
        (document.links || []).forEach(linkRow);
        scheduleTopology();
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
                $('<button type="button" class="btn btn-sm btn-outline-secondary me-1">Ansible preview</button>').on('click', function () {
                    const generation = ++previewGeneration;
                    $('#error, #inventory-preview').addClass('d-none');
                    $.getJSON('/api/environments/' + environment.id + '/ansible-inventory-preview').done(function (preview) {
                        if (generation !== previewGeneration) return;
                        $('#inventory-preview-title').text('Ansible inventory preview: ' + environment.name);
                        const warnings = $('#inventory-preview-warnings').empty();
                        preview.warnings.forEach(warning => warnings.append($('<li>').text(warning)));
                        preview.unsupportedComponents.forEach(component =>
                            warnings.append($('<li>').text('Omitted: ' + component.id + ' (' + component.type + ')')));
                        $('#inventory-preview-content').text(JSON.stringify(preview.inventory, null, 2));
                        $('#inventory-preview').removeClass('d-none');
                    }).fail(function (xhr) { if (generation === previewGeneration) showError(xhr); });
                }).appendTo(actions);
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
    $('#environment-form').on('input change', scheduleTopology);
    $(window).on('resize', function () { if (topology) topology.resize(); });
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
    scheduleTopology();
    $.when($.getJSON('/api/csrf'), $.getJSON('/api/machines'), $.getJSON('/api/components'))
        .done(function (token, inventory, catalogue) {
            csrf = token[0];
            machines = inventory[0];
            types = catalogue[0];
            $('#environment-form :input, #import-file').prop('disabled', false);
            loadEnvironments();
        }).fail(showError);
});
