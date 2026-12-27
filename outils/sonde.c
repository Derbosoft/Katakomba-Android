/* Petit client d'essai, le même sur toutes les versions d'Android (leur « nc »
 * change de l'une à l'autre).
 *   sonde http HÔTE CHEMIN     affiche la réponse, 20 s au plus
 *   sonde udp ADRESSE PORT     affiche « refusé MS » ou « muet »               */
#include <errno.h>
#include <netdb.h>
#include <poll.h>
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <time.h>
#include <unistd.h>

int main(int c, char **v) {
    if (c != 4) return 2;
    int udp = !strcmp(v[1], "udp");
    struct addrinfo h = {.ai_family = AF_INET, .ai_socktype = udp ? SOCK_DGRAM : SOCK_STREAM}, *a;
    alarm(20);
    int e = getaddrinfo(v[2], udp ? v[3] : "80", &h, &a);
    if (e) return printf("nom : %s\n", gai_strerror(e)), 1;
    int s = socket(a->ai_family, a->ai_socktype, 0);
    if (connect(s, a->ai_addr, a->ai_addrlen)) return printf("connexion : %s\n", strerror(errno)), 1;
    char t[4096];
    if (udp) {
        struct timespec d, f;
        clock_gettime(CLOCK_MONOTONIC, &d);
        send(s, "x", 1, 0);
        struct pollfd p = {s, POLLIN, 0};
        if (poll(&p, 1, 3000) <= 0) return puts("muet"), 1;
        clock_gettime(CLOCK_MONOTONIC, &f);
        int refus = recv(s, t, sizeof t, 0) < 0 && errno == ECONNREFUSED;
        printf("%s %ld ms\n", refus ? "refusé" : "reçu", (f.tv_sec - d.tv_sec) * 1000 + (f.tv_nsec - d.tv_nsec) / 1000000);
        return 0;
    }
    int n = snprintf(t, sizeof t, "GET %s HTTP/1.0\r\nHost: %s\r\n\r\n", v[3], v[2]);
    write(s, t, n);
    while ((n = read(s, t, sizeof t)) > 0) fwrite(t, 1, n, stdout);
    return n < 0;
}
