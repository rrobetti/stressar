$(function () {
    let csrf;
    let editing = null;
    const error = $('#error');

    function showError(xhr) {
        const detail = xhr.responseJSON && xhr.responseJSON.error;
        error.text(detail || ('Request failed (' + xhr.status + ').')).removeClass('d-none');
    }

    function request(url, method, data, contentType) {
        return $.ajax({url: url, method: method, data: data, contentType: contentType,
            headers: {[csrf.headerName]: csrf.token}});
    }

    function groupRow(group) {
        const row = $('<div class="row g-2 align-items-center mb-2">');
        const name = $('<input class="form-control group-name" aria-label="Group name" placeholder="Group name" required>');
        const weight = $('<input class="form-control group-weight" aria-label="Group weight" type="number" min="1" max="9007199254740991" required>');
        name.val(group.queryGroup);
        weight.val(group.weight);
        row.append($('<div class="col-md-4">').append(name), $('<div class="col-md-2">').append(weight));
        row.append($('<div class="col-md-2">').append(
            $('<button type="button" class="btn btn-outline-danger">Remove group</button>').on('click', function () { row.remove(); })));
        $('#groups').append(row);
    }

    function stepRow(step) {
        const row = $('<div class="row g-2 align-items-center mb-2">');
        const type = $('<select class="form-select step-type" aria-label="Step type"><option value="WARMUP">Warmup</option><option value="LOAD">Load</option></select>').val(step.type);
        const rate = $('<input class="form-control step-rate" aria-label="Target RPS" type="number" min="1" max="9007199254740991" required>').val(step.targetRps);
        const duration = $('<input class="form-control step-duration" aria-label="Duration seconds" type="number" min="1" max="9007199254740991" required>').val(step.durationSeconds);
        row.append($('<div class="col-md-2">').append(type), $('<div class="col-md-2">').append(rate),
            $('<div class="col-md-2">').append(duration));
        const actions = $('<div class="col-md-6">');
        $('<button type="button" class="btn btn-outline-secondary me-1">Up</button>').on('click', function () {
            row.prev().before(row); updateDuration();
        }).appendTo(actions);
        $('<button type="button" class="btn btn-outline-secondary me-1">Down</button>').on('click', function () {
            row.next().after(row); updateDuration();
        }).appendTo(actions);
        $('<button type="button" class="btn btn-outline-secondary me-1">Duplicate</button>').on('click', function () {
            const copy = stepRow({type: type.val(), targetRps: rate.val(), durationSeconds: duration.val()});
            row.after(copy); updateDuration();
        }).appendTo(actions);
        $('<button type="button" class="btn btn-outline-danger">Remove step</button>').on('click', function () {
            row.remove(); updateDuration();
        }).appendTo(actions);
        row.append(actions);
        $('#steps').append(row);
        updateDuration();
        return row;
    }

    function updateDuration() {
        let total = 0;
        $('.step-duration').each(function () { total += Number($(this).val()) || 0; });
        $('#duration').text(Number.isSafeInteger(total) ? 'Expected duration: ' + total + ' seconds'
            : "Total duration exceeds the editor's exact numeric range.");
    }

    function editor(plan, id) {
        editing = id;
        $('#editor-title').text(id ? 'Edit plan' : 'New plan');
        $('#name').val(plan.name || '');
        $('#description').val(plan.description || '');
        $('#groups, #steps').empty();
        (plan.workload ? plan.workload.distribution : []).forEach(groupRow);
        (plan.steps || []).forEach(stepRow);
        updateDuration();
    }

    function loadPlans() {
        $.getJSON('/api/plans').done(function (plans) {
            const table = $('#plans').empty();
            plans.forEach(function (plan) {
                const row = $('<tr>').append($('<td>').text(plan.name), $('<td>').text(plan.durationSeconds + ' s'));
                const actions = $('<td>');
                function loadForEditing(clone) {
                    $.getJSON('/api/plans/' + plan.id).done(function (document) {
                        const values = document.workload.distribution.map(group => group.weight)
                            .concat(document.steps.flatMap(step => [step.targetRps, step.durationSeconds]));
                        if (!values.every(Number.isSafeInteger)) {
                            error.text('This plan contains numbers too large to edit exactly in the browser.').removeClass('d-none');
                            return;
                        }
                        if (clone) document.name += ' copy';
                        editor(document, clone ? null : plan.id);
                    }).fail(showError);
                }
                $('<button type="button" class="btn btn-sm btn-outline-primary me-1">Edit</button>').on('click', function () { loadForEditing(false); }).appendTo(actions);
                $('<button type="button" class="btn btn-sm btn-outline-secondary me-1">Clone</button>').on('click', function () { loadForEditing(true); }).appendTo(actions);
                $('<a class="btn btn-sm btn-outline-secondary me-1">JSON</a>').attr({href: '/api/plans/' + plan.id, download: 'plan.json'}).appendTo(actions);
                $('<a class="btn btn-sm btn-outline-secondary me-1">YAML</a>').attr({href: '/api/plans/' + plan.id + '/yaml', download: 'plan.yaml'}).appendTo(actions);
                $('<button type="button" class="btn btn-sm btn-outline-danger">Remove</button>').on('click', function () {
                    if (window.confirm('Remove this saved plan?')) request('/api/plans/' + plan.id, 'DELETE').done(loadPlans).fail(showError);
                }).appendTo(actions);
                row.append(actions).appendTo(table);
            });
        }).fail(showError);
    }

    $('#new-plan').on('click', function () { editor({}, null); });
    $('#add-group').on('click', function () { groupRow({queryGroup: '', weight: 1}); });
    $('#add-step').on('click', function () { stepRow({type: 'LOAD', targetRps: 10, durationSeconds: 5}); });
    $('#steps').on('input', '.step-duration', updateDuration);
    $('#plan-form').on('submit', function (event) {
        event.preventDefault();
        error.addClass('d-none');
        const plan = {schemaVersion: 1, name: $('#name').val(),
            workload: {mode: 'OPEN_LOOP', distribution: []}, steps: []};
        const description = $('#description').val();
        if (description.trim()) plan.description = description;
        $('#groups > div').each(function () {
            plan.workload.distribution.push({queryGroup: $(this).find('.group-name').val(),
                weight: Number($(this).find('.group-weight').val())});
        });
        $('#steps > div').each(function () {
            plan.steps.push({type: $(this).find('.step-type').val(),
                targetRps: Number($(this).find('.step-rate').val()),
                durationSeconds: Number($(this).find('.step-duration').val())});
        });
        request('/api/plans' + (editing ? '/' + editing : ''), editing ? 'PUT' : 'POST',
            JSON.stringify(plan), 'application/json').done(function () {
            editor({}, null); loadPlans();
        }).fail(showError);
    });
    $('#import').on('change', function () {
        const file = this.files[0];
        this.value = '';
        if (!file) return;
        if (file.size > 1048576) {
            error.text('Plan exceeds 1 MiB.').removeClass('d-none'); return;
        }
        file.text().then(function (text) {
            request('/api/plans', 'POST', text, 'text/plain').done(loadPlans).fail(showError);
        }).catch(function () { error.text('Unable to read the selected file.').removeClass('d-none'); });
    });
    $.getJSON('/api/csrf').done(function (token) { csrf = token; loadPlans(); }).fail(showError);
});
