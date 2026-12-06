$(function () {
    let components = [];
    function render() {
        const filter = $('#filter').val().trim().toLowerCase();
        const table = $('#components').empty();
        components.filter(component => [component.name, component.category, component.description, component.id]
            .some(value => value.toLowerCase().includes(filter))).forEach(function (component) {
            const row = $('<tr>');
            [component.name, component.category, component.description, component.id].forEach(function (value) {
                row.append($('<td>').text(value));
            });
            table.append(row);
        });
    }
    $('#filter').on('input', render);
    $.getJSON('/api/components').done(function (result) {
        components = result;
        render();
    }).fail(function (xhr) {
        $('#error').text('Unable to load component catalogue (' + xhr.status + ').').removeClass('d-none');
    });
});
