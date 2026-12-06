$(function () {
    let csrf;
    let editing = null;
    let plans = [];
    let environments = [];
    let bindingState = null;
    const error = $('#error');

    function showError(xhr) {
        error.text((xhr.responseJSON && xhr.responseJSON.error) || ('Request failed (' + xhr.status + ').'))
            .removeClass('d-none');
    }

    function request(url, method, data) {
        return $.ajax({url: url, method: method, data: data, contentType: 'application/json',
            headers: {[csrf.headerName]: csrf.token}});
    }

    function addEnvironment(id) {
        const environment = environments.find(item => item.id === id);
        if (!environment) {
            error.text('An environment is unavailable; reload this page.').removeClass('d-none');
            return false;
        }
        const row = $('<li class="mb-2">').attr('data-id', id).append($('<span class="me-2">').text(environment.name));
        $('<button type="button" class="btn btn-sm btn-outline-secondary me-1">Up</button>').on('click', function () {
            row.prev().before(row);
        }).appendTo(row);
        $('<button type="button" class="btn btn-sm btn-outline-secondary me-1">Down</button>').on('click', function () {
            row.next().after(row);
        }).appendTo(row);
        $('<button type="button" class="btn btn-sm btn-outline-danger">Remove</button>').on('click', function () {
            row.remove();
        }).appendTo(row);
        $('#selected-environments').append(row);
        return true;
    }

    function editor(experiment, id) {
        if (experiment.planId && !plans.some(plan => plan.id === experiment.planId)) {
            error.text('The referenced plan is unavailable; reload this page.').removeClass('d-none');
            return;
        }
        if ((experiment.environmentIds || []).some(env => !environments.some(item => item.id === env))) {
            error.text('A referenced environment is unavailable; reload this page.').removeClass('d-none');
            return;
        }
        editing = id;
        $('#editor-title').text(id ? 'Edit experiment' : 'New experiment');
        $('#name').val(experiment.name || '');
        $('#description').val(experiment.description || '');
        $('#plan').val(experiment.planId || '');
        $('#selected-environments').empty();
        (experiment.environmentIds || []).forEach(addEnvironment);
    }

    function loadExperiments() {
        $.getJSON('/api/experiments').done(function (items) {
            const table = $('#experiments').empty();
            items.forEach(function (item) {
                const plan = plans.find(value => value.id === item.planId);
                const row = $('<tr>').append($('<td>').text(item.name),
                    $('<td>').text(plan ? plan.name : 'Unavailable'), $('<td>').text(item.environmentCount));
                const actions = $('<td>');
                function loadForEditing() {
                    $.getJSON('/api/experiments/' + item.id).done(function (definition) {
                        editor(definition, item.id);
                    }).fail(showError);
                }
                $('<button type="button" class="btn btn-sm btn-outline-primary me-1">Edit</button>')
                    .on('click', loadForEditing).appendTo(actions);
                $('<button type="button" class="btn btn-sm btn-outline-secondary me-1">Clone</button>')
                    .on('click', function () {
                        const name = window.prompt('Name for the cloned experiment:', item.name + ' copy');
                        if (name !== null) request('/api/experiments/' + item.id + '/clone', 'POST',
                            JSON.stringify({name: name})).done(loadExperiments).fail(showError);
                    }).appendTo(actions);
                $('<button type="button" class="btn btn-sm btn-outline-secondary me-1">SQL bindings</button>')
                    .on('click', function () { loadBindings(item.id, item.name); }).appendTo(actions);
                $('<button type="button" class="btn btn-sm btn-outline-secondary me-1">Capture configuration</button>')
                    .on('click', function () {
                        request('/api/experiments/' + item.id + '/snapshots', 'POST').done(loadSnapshots).fail(showError);
                    }).appendTo(actions);
                $('<button type="button" class="btn btn-sm btn-outline-danger">Remove</button>').on('click', function () {
                    if (window.confirm('Remove this experiment definition?'))
                        request('/api/experiments/' + item.id, 'DELETE').done(loadExperiments).fail(showError);
                }).appendTo(actions);
                row.append(actions).appendTo(table);
            });
        }).fail(showError);
    }

    function loadBindings(id, name) {
        $.getJSON('/api/experiments/' + id + '/sql-bindings').done(function (state) {
            if (!Number.isSafeInteger(state.version)) {
                error.text('The binding version is too large to edit exactly in this browser.').removeClass('d-none');
                return;
            }
            $.when($.getJSON('/api/plans/' + state.planId), $.getJSON('/api/sql-workloads'))
                .done(function (planResponse, workloadResponse) {
                    const groups = planResponse[0].workload.distribution.map(group => group.queryGroup);
                    const workloads = workloadResponse[0];
                    if (groups.length > 1000) {
                        error.text('This plan has too many groups for the browser editor; use the API.').removeClass('d-none');
                        return;
                    }
                    if (state.bindings.some(binding => !groups.includes(binding.queryGroup)
                        || !workloads.some(workload => workload.id === binding.sqlWorkloadId))) {
                        error.text('A binding references an unavailable group or workload; reload the page.').removeClass('d-none');
                        return;
                    }
                    bindingState = {id: id, planId: state.planId, version: state.version};
                    $('#binding-title').text('SQL group bindings: ' + name);
                    const rows = $('#binding-rows').empty();
                    groups.forEach(function (group) {
                        const row = $('<div class="mb-2">');
                        const label = $('<label class="form-label">').text(group);
                        const select = $('<select class="form-select binding-workload">').attr('aria-label', 'SQL workload for ' + group)
                            .data('group', group).append($('<option value="">Unbound</option>'));
                        workloads.forEach(workload => select.append($('<option>').val(workload.id).text(workload.name)));
                        const existing = state.bindings.find(binding => binding.queryGroup === group);
                        if (existing) select.val(existing.sqlWorkloadId);
                        row.append(label, select).appendTo(rows);
                    });
                    error.addClass('d-none');
                    $('#binding-section').removeClass('d-none');
                }).fail(showError);
        }).fail(showError);
    }

    function loadSnapshots() {
        $.getJSON('/api/experiment-snapshots').done(function (items) {
            const table = $('#snapshots').empty();
            items.forEach(function (item) {
                const row = $('<tr>').append($('<td>').text(item.experimentName), $('<td>').text(item.capturedAt));
                const actions = $('<td>');
                $('<a class="btn btn-sm btn-outline-primary me-1">View JSON</a>')
                    .attr('href', '/api/experiment-snapshots/' + item.id).appendTo(actions);
                $('<a class="btn btn-sm btn-outline-secondary me-1">View CLI SQL mix</a>')
                    .attr('href', '/api/experiment-snapshots/' + item.id + '/sql-mix').appendTo(actions);
                $('<button type="button" class="btn btn-sm btn-outline-danger">Delete snapshot</button>')
                    .on('click', function () {
                        if (window.confirm('Delete this configuration snapshot?'))
                            request('/api/experiment-snapshots/' + item.id, 'DELETE').done(loadSnapshots).fail(showError);
                    }).appendTo(actions);
                row.append(actions).appendTo(table);
            });
        }).fail(showError);
    }

    $('#new').on('click', function () { error.addClass('d-none'); editor({}, null); });
    $('#close-bindings').on('click', function () { bindingState = null; $('#binding-section').addClass('d-none'); });
    $('#binding-form').on('submit', function (event) {
        event.preventDefault();
        if (!bindingState) return;
        const bindings = [];
        $('.binding-workload').each(function () {
            if ($(this).val()) bindings.push({queryGroup: $(this).data('group'), sqlWorkloadId: $(this).val()});
        });
        request('/api/experiments/' + bindingState.id + '/sql-bindings', 'PUT',
            JSON.stringify({planId: bindingState.planId, version: bindingState.version, bindings: bindings}))
            .done(function (state) {
                bindingState.version = state.version;
                error.addClass('d-none');
                $('#binding-section').addClass('d-none');
                bindingState = null;
            }).fail(showError);
    });
    $('#add-environment').on('click', function () {
        const id = $('#environment').val();
        if (!id) return;
        if ($('#selected-environments > li').toArray().some(row => $(row).attr('data-id') === id)) {
            error.text('This environment is already selected.').removeClass('d-none');
            return;
        }
        error.addClass('d-none');
        addEnvironment(id);
    });
    $('#experiment-form').on('submit', function (event) {
        event.preventDefault();
        error.addClass('d-none');
        const ids = $('#selected-environments > li').toArray().map(row => $(row).attr('data-id'));
        if (!ids.length) {
            error.text('Select at least one environment.').removeClass('d-none');
            return;
        }
        const definition = {name: $('#name').val(), description: $('#description').val(),
            planId: $('#plan').val(), environmentIds: ids};
        request('/api/experiments' + (editing ? '/' + editing : ''), editing ? 'PUT' : 'POST',
            JSON.stringify(definition)).done(function () { editor({}, null); loadExperiments(); }).fail(showError);
    });

    $.getJSON('/api/csrf').done(function (token) {
        csrf = token;
        $.when($.getJSON('/api/plans'), $.getJSON('/api/environments')).done(function (planResponse, envResponse) {
            plans = planResponse[0];
            environments = envResponse[0];
            const planSelect = $('#plan').append($('<option value="">Select a plan</option>'));
            plans.forEach(plan => planSelect.append($('<option>').val(plan.id).text(plan.name)));
            const envSelect = $('#environment').append($('<option value="">Select an environment</option>'));
            environments.forEach(env => envSelect.append($('<option>').val(env.id).text(env.name)));
            $('#save').prop('disabled', false);
            loadExperiments();
            loadSnapshots();
        }).fail(showError);
    }).fail(showError);
});
