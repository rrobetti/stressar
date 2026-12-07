$(function () {
    const links = [
        ['/', 'Machines'],
        ['/environments.html', 'Environments'],
        ['/components.html', 'Components'],
        ['/plans.html', 'Test plans'],
        ['/sql-workloads.html', 'SQL workloads'],
        ['/experiments.html', 'Experiments'],
        ['/monitoring.html', 'Monitoring']
    ];
    const header = $('<header class="bg-dark text-white">');
    const bar = $('<div class="container-fluid px-3 px-lg-4 py-3 d-flex align-items-center justify-content-between gap-3">');
    bar.append($('<a class="navbar-brand fw-bold fs-4 text-white" href="/">').text('STRESSAR'));
    const logout = $('<button class="btn btn-outline-light btn-sm" type="button">').text('Sign out');
    logout.on('click', function () {
        logout.prop('disabled', true);
        $.getJSON('/api/csrf').done(function (csrf) {
            $.ajax({url: '/logout', method: 'POST', headers: {[csrf.headerName]: csrf.token}})
                .done(function () { window.location.assign('/login?logout'); })
                .fail(function () {
                    $('#error').text('Sign out failed. Please try again.').removeClass('d-none');
                    logout.prop('disabled', false);
                });
        }).fail(function () {
            $('#error').text('Could not obtain a sign-out token. Please try again.').removeClass('d-none');
            logout.prop('disabled', false);
        });
    });
    header.append(bar.append(logout));
    const nav = $('<nav class="bg-white border-bottom" aria-label="Main navigation">');
    const navLinks = $('<div class="nav nav-underline flex-nowrap overflow-auto">');
    links.forEach(function (item) {
        const link = $('<a class="nav-link text-nowrap">').attr('href', item[0]).text(item[1]);
        if (window.location.pathname === item[0] || (item[0] === '/' && window.location.pathname === '/index.html')) {
            link.addClass('active').attr('aria-current', 'page');
        }
        navLinks.append(link);
    });
    nav.append($('<div class="container-fluid px-3 px-lg-4">').append(navLinks));
    $('#app-header').append(header, nav);
});
