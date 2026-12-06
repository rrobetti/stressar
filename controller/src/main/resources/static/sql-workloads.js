$(function () {
    let csrf;
    let editing = null;
    let editGeneration = 0;
    let loadGeneration = 0;
    const example = '{\n  "schemaVersion": 1,\n  "name": "lookup",\n  "statements": [\n'
        + '    {"name": "find", "sql": "SELECT ?", "parameters": [{"type": "LONG", "value": 1}]}\n  ]\n}';

    function showError(xhr) {
        $('#error').text((xhr.responseJSON && xhr.responseJSON.error) || ('Request failed (' + xhr.status + ').'))
            .removeClass('d-none');
    }

    function editor(text, id) {
        editing = id;
        $('#editor-title').text(id ? 'Edit workload' : 'New workload');
        $('#document').val(text);
        $('#error, #notice').addClass('d-none');
    }

    function loadWorkloads() {
        const generation = ++loadGeneration;
        $.getJSON('/api/sql-workloads').done(function (workloads) {
            if (generation !== loadGeneration) return;
            const table = $('#workloads').empty();
            workloads.forEach(function (workload) {
                const row = $('<tr>').append($('<td>').text(workload.name), $('<td>').text(workload.statementCount));
                const actions = $('<td>');
                function load(clone) {
                    const generation = ++editGeneration;
                    $.ajax({url: '/api/sql-workloads/' + workload.id, dataType: 'text'}).done(function (text) {
                        if (generation === editGeneration) editor(text, clone ? null : workload.id);
                    }).fail(function (xhr) { if (generation === editGeneration) showError(xhr); });
                }
                $('<button type="button" class="btn btn-sm btn-outline-primary me-1">Edit</button>')
                    .on('click', function () { load(false); }).appendTo(actions);
                $('<button type="button" class="btn btn-sm btn-outline-secondary me-1">Clone</button>')
                    .on('click', function () { load(true); }).appendTo(actions);
                $('<a class="btn btn-sm btn-outline-secondary me-1">JSON</a>')
                    .attr({href: '/api/sql-workloads/' + workload.id, download: 'sql-workload.json'}).appendTo(actions);
                $('<a class="btn btn-sm btn-outline-secondary me-1">YAML</a>')
                    .attr({href: '/api/sql-workloads/' + workload.id + '/yaml', download: 'sql-workload.yaml'}).appendTo(actions);
                $('<button type="button" class="btn btn-sm btn-outline-danger">Remove</button>').on('click', function () {
                    if (!window.confirm('Remove this SQL workload definition?')) return;
                    $.ajax({url: '/api/sql-workloads/' + workload.id, method: 'DELETE',
                        headers: {[csrf.headerName]: csrf.token}}).done(function () {
                        editGeneration++;
                        if (editing === workload.id) editor(example, null);
                        loadWorkloads();
                    }).fail(function (xhr) { if (generation === loadGeneration) showError(xhr); });
                }).appendTo(actions);
                row.append(actions).appendTo(table);
            });
        }).fail(showError);
    }

    function send(url, method) {
        $('#error, #notice').addClass('d-none');
        return $.ajax({url: url, method: method, data: $('#document').val(), contentType: 'text/plain; charset=utf-8',
            headers: {[csrf.headerName]: csrf.token}});
    }

    $('#new').on('click', function () { editGeneration++; editor(example, null); });
    $('#import').on('change', function () {
        const file = this.files[0];
        this.value = '';
        const generation = ++editGeneration;
        if (!file) return;
        if (file.size > 1048576) {
            $('#error').text('SQL workload exceeds 1 MiB.').removeClass('d-none');
            return;
        }
        file.arrayBuffer().then(function (bytes) {
            const text = new TextDecoder('utf-8', {fatal: true}).decode(bytes);
            if (generation === editGeneration) editor(text, null);
        }).catch(function () {
            if (generation === editGeneration) $('#error').text('Unable to read the file as UTF-8.').removeClass('d-none');
        });
    });
    $('#document').on('input', function () { editGeneration++; $('#notice').addClass('d-none'); });
    $('#validate').on('click', function () {
        const generation = editGeneration;
        send('/api/sql-workloads/validate', 'POST').done(function () {
            if (generation === editGeneration) $('#notice').text('Valid definition; no SQL was executed.').removeClass('d-none');
        }).fail(function (xhr) { if (generation === editGeneration) showError(xhr); });
    });
    $('#workload-form').on('submit', function (event) {
        event.preventDefault();
        const generation = editGeneration;
        const button = $(this).find('button[type=submit]').prop('disabled', true);
        send('/api/sql-workloads' + (editing ? '/' + editing : ''), editing ? 'PUT' : 'POST')
            .done(function () {
                if (generation === editGeneration) { editGeneration++; editor(example, null); }
                loadWorkloads();
            }).fail(function (xhr) { if (generation === editGeneration) showError(xhr); })
            .always(function () { button.prop('disabled', false); });
    });
    editor(example, null);
    $.getJSON('/api/csrf').done(function (token) {
        csrf = token;
        $('#workload-form button').prop('disabled', false);
        loadWorkloads();
    }).fail(showError);
});
