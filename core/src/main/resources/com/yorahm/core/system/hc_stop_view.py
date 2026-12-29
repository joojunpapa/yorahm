# A stop normally needs only the plain screen. Ask for colour separately if that screen cannot tell a hint from a draft.
class Hc(Hc):
    read = Hc.plain_read
