/* Émetteur UDP serré, pour les tests de fuite : un paquet par milliseconde vers
 * 8.8.4.4:4433.  `ping` ne descend sous 200 ms que pour root, qu'Android
 * exempte du « blocage total » : root mesurerait des fuites imaginaires. */
#include <arpa/inet.h>
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <time.h>
#include <unistd.h>

int main(int argc, char **argv) {
    int n = argc > 1 ? atoi(argv[1]) * 1000 : 10000, partis = 0, refus = 0;
    struct sockaddr_in a = { .sin_family = AF_INET, .sin_port = htons(4433) };
    inet_pton(AF_INET, "8.8.4.4", &a.sin_addr);
    while (n-- > 0) {
        /* Une socket neuve à chaque fois : la route est choisie à l'envoi. */
        int s = socket(AF_INET, SOCK_DGRAM, 0);
        if (s >= 0 && sendto(s, "x", 1, 0, (struct sockaddr *)&a, sizeof a) == 1) partis++;
        else refus++;
        if (s >= 0) close(s);
        nanosleep(&(struct timespec){ .tv_nsec = 1000000 }, NULL);
    }
    printf("uid %d : %d envoyés, %d refusés\n", getuid(), partis, refus);
    return 0;
}
