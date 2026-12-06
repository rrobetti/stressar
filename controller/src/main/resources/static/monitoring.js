$(function () {
    let csrf;
    let editing = null;
    let timer = null;
    let generation = 0;
    const chart = echarts.init(document.getElementById('chart'));
    const error = $('#error');

    function showError(xhr) {
        error.text((xhr.responseJSON && xhr.responseJSON.error) || ('Request failed (' + xhr.status + ').'))
            .removeClass('d-none');
    }

    function request(url, method, data) {
        return $.ajax({url: url, method: method, data: data, contentType: 'application/json',
            headers: {[csrf.headerName]: csrf.token}});
    }

    function reset() {
        editing = null;
        $('#name, #url').val('');
    }

    function stopLive(message) {
        generation++;
        clearTimeout(timer);
        timer = null;
        $('#live').prop('checked', false);
        $('#live-status').text(message || '');
    }

    function clearResults() {
        chart.clear();
        $('#result, #chart-notice').text('');
    }

    function load() {
        $.getJSON('/api/monitoring-profiles').done(function (profiles) {
            const table = $('#profiles').empty();
            const selected = $('#profile').val();
            const select = $('#profile').empty().append($('<option value="">Select a profile</option>'));
            profiles.forEach(function (profile) {
                select.append($('<option>').val(profile.id).text(profile.name));
                const row = $('<tr>').append($('<td>').text(profile.name), $('<td>').text(profile.prometheusUrl));
                const actions = $('<td>');
                $('<button type="button" class="btn btn-sm btn-outline-primary me-1">Edit</button>').on('click', function () {
                    editing = profile.id;
                    $('#name').val(profile.name);
                    $('#url').val(profile.prometheusUrl);
                }).appendTo(actions);
                $('<button type="button" class="btn btn-sm btn-outline-danger">Delete</button>').on('click', function () {
                    if (window.confirm('Delete this monitoring profile?')) {
                        stopLive('Auto-refresh stopped because profiles changed.');
                        clearResults();
                        request('/api/monitoring-profiles/' + profile.id, 'DELETE').done(load).fail(showError);
                    }
                }).appendTo(actions);
                row.append(actions).appendTo(table);
            });
            if (profiles.some(profile => profile.id === selected)) select.val(selected);
        }).fail(showError);
    }

    $('#cancel').on('click', reset);
    $('#profile-form').on('submit', function (event) {
        event.preventDefault();
        stopLive('Auto-refresh stopped because profiles changed.');
        clearResults();
        request('/api/monitoring-profiles' + (editing ? '/' + editing : ''), editing ? 'PUT' : 'POST',
            JSON.stringify({name: $('#name').val(), prometheusUrl: $('#url').val()}))
            .done(function () { error.addClass('d-none'); reset(); load(); }).fail(showError);
    });
    $('#query-form').on('submit', function (event) {
        event.preventDefault();
        stopLive('');
        error.addClass('d-none');
        clearResults();
        $('#run, #range').prop('disabled', true);
        const requestGeneration = generation;
        request('/api/monitoring-profiles/' + $('#profile').val() + '/instant-query', 'POST',
            JSON.stringify({query: $('#query').val()}))
            .done(function (result) {
                if (requestGeneration === generation) $('#result').text(JSON.stringify(result, null, 2));
            }).fail(function (xhr) {
                if (requestGeneration === generation) showError(xhr);
            }).always(function () { $('#run, #range').prop('disabled', false); });
    });
    function runRange() {
        clearTimeout(timer);
        timer = null;
        const requestGeneration = ++generation;
        const form = $('#query-form')[0];
        if (!form.reportValidity()) {
            stopLive('Auto-refresh stopped: correct the query fields.');
            return;
        }
        const windowSeconds = Number($('#window').val());
        const step = Number($('#step').val());
        const end = Math.floor(Date.now() / 1000);
        if (!Number.isSafeInteger(windowSeconds) || !Number.isSafeInteger(step)
            || windowSeconds > end || Math.floor(windowSeconds / step) + 1 > 11000) {
            error.text('Invalid range or step; at most 11000 points per series are supported.').removeClass('d-none');
            stopLive('Auto-refresh stopped: invalid range.');
            return;
        }
        error.addClass('d-none');
        clearResults();
        $('#run, #range').prop('disabled', true);
        let valid = false;
        request('/api/monitoring-profiles/' + $('#profile').val() + '/range-query', 'POST',
            JSON.stringify({query: $('#query').val(), start: end - windowSeconds, end: end, step: step}))
            .done(function (result) {
                if (requestGeneration !== generation) return;
                $('#result').text(JSON.stringify(result, null, 2));
                try {
                    const rows = result.response.data.result;
                    if (!Array.isArray(rows) || rows.length > 100) throw new Error('Chart supports at most 100 series.');
                    let samples = 0;
                    const series = rows.map(function (row) {
                        if (!row.metric || typeof row.metric !== 'object' || Array.isArray(row.metric) || !Array.isArray(row.values)
                            || row.histograms) throw new Error('Unsupported Prometheus series; see raw response.');
                        samples += row.values.length;
                        if (samples > 100000) throw new Error('Chart supports at most 100000 samples.');
                        const points = row.values.map(function (value) {
                            if (!Array.isArray(value) || value.length !== 2 || !Number.isFinite(value[0])
                                || !Number.isFinite(value[0] * 1000)
                                || typeof value[1] !== 'string'
                                || !/^(?:[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?|NaN|[+-]?Inf)$/.test(value[1]))
                                throw new Error('Unsupported Prometheus sample; see raw response.');
                            const numeric = Number(value[1]);
                            return [value[0] * 1000, Number.isFinite(numeric) ? numeric : null];
                        });
                        return {name: JSON.stringify(row.metric), type: 'line', showSymbol: false, data: points};
                    });
                    const warnings = result.response.warnings;
                    if (warnings !== undefined && (!Array.isArray(warnings) || warnings.some(w => typeof w !== 'string')))
                        throw new Error('Unsupported Prometheus warnings; see raw response.');
                    $('#chart-notice').text((!series.length ? 'No series returned. ' : '')
                        + (warnings && warnings.length ? 'Prometheus warnings: ' + warnings.join('; ') : ''));
                    chart.setOption({tooltip: {show: false}, legend: {type: 'scroll'},
                        xAxis: {type: 'time'}, yAxis: {type: 'value', scale: true}, series: series});
                    $('#live-status').text('Last range end: ' + new Date(end * 1000).toISOString());
                    valid = true;
                } catch (problem) {
                    chart.clear();
                    error.text(problem.message).removeClass('d-none');
                    stopLive('Auto-refresh stopped: chart data could not be displayed.');
                }
            }).fail(function (xhr) {
                if (requestGeneration !== generation) return;
                showError(xhr);
                stopLive('Auto-refresh stopped: query failed.');
            }).always(function () {
                $('#run, #range').prop('disabled', false);
                if (valid && requestGeneration === generation && $('#live').prop('checked')) {
                    timer = setTimeout(refreshWhenVisible, 15000);
                }
            });
    }

    function refreshWhenVisible() {
        if (!$('#live').prop('checked')) return;
        if (document.hidden) {
            $('#live-status').text('Auto-refresh paused while this page is hidden.');
            timer = setTimeout(refreshWhenVisible, 15000);
        } else runRange();
    }

    $('#range').on('click', runRange);
    $('#live').on('change', function () {
        if (!this.checked) stopLive('Auto-refresh stopped.');
        else $('#live-status').text('Select Chart range to start auto-refresh.');
    });
    $('#profile, #query, #window, #step').on('input change', function () {
        stopLive($('#live').prop('checked') ? 'Auto-refresh stopped because query fields changed.' : '');
        clearResults();
    });
    $(window).on('beforeunload', function () { clearTimeout(timer); });
    $(window).on('resize', function () { chart.resize(); });
    $.getJSON('/api/csrf').done(function (token) {
        csrf = token;
        $('#save, #run, #range').prop('disabled', false);
        load();
    }).fail(showError);
});
