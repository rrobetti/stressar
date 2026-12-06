$(function () {
    let csrf;
    let editing = null;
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
                    if (window.confirm('Delete this monitoring profile?'))
                        request('/api/monitoring-profiles/' + profile.id, 'DELETE').done(load).fail(showError);
                }).appendTo(actions);
                row.append(actions).appendTo(table);
            });
            if (profiles.some(profile => profile.id === selected)) select.val(selected);
        }).fail(showError);
    }

    $('#cancel').on('click', reset);
    $('#profile-form').on('submit', function (event) {
        event.preventDefault();
        request('/api/monitoring-profiles' + (editing ? '/' + editing : ''), editing ? 'PUT' : 'POST',
            JSON.stringify({name: $('#name').val(), prometheusUrl: $('#url').val()}))
            .done(function () { error.addClass('d-none'); reset(); load(); }).fail(showError);
    });
    $('#query-form').on('submit', function (event) {
        event.preventDefault();
        error.addClass('d-none');
        $('#result').text('');
        $('#run').prop('disabled', true);
        request('/api/monitoring-profiles/' + $('#profile').val() + '/instant-query', 'POST',
            JSON.stringify({query: $('#query').val()}))
            .done(function (result) { $('#result').text(JSON.stringify(result, null, 2)); })
            .fail(showError).always(function () { $('#run').prop('disabled', false); });
    });
    $.getJSON('/api/csrf').done(function (token) {
        csrf = token;
        $('#save, #run').prop('disabled', false);
        load();
    }).fail(showError);
});
