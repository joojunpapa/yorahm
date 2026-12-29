# Yorahm's own system: whether it is there, what it can, and all of its sessions. Behind yorahm_records.py.


class Yorahm(Yorahm):
    can = ["read", "type", "start", "kill", "remove", "label", "again"]
    tested = ("1",)

    def here(self):
        """Each session has a program of its own, so there is nothing that could be down. Those that run go on when the file has been taken away; the
        folder alone is what is left of it."""
        path = os.path.join(self.FOLDER, "yorahm.py")
        program = slurp(path)
        if not program and not self.ids():
            try:
                if not os.path.getsize(path):
                    return no("not_here")
            except (FileNotFoundError, NotADirectoryError):
                return no("not_here")
            except OSError as trouble:
                raise NoAnswer("output", str(trouble))
        version = re.search(rb'^VERSION, PROGRAM = "([^"]+)"', program, re.M)
        return dict({"running": True}, **({"version": version.group(1).decode()} if version else {})), True

    def ids(self):
        """All that has a socket or a note there."""
        try:
            return sorted({name[:10] for name in os.listdir(self.FOLDER) if self.ID.fullmatch(name[:10]) and name[10:] in ("", ".json", ".json.new")})
        except FileNotFoundError:
            return []
        except OSError as trouble:
            raise NoAnswer("output", str(trouble))

    def list(self):
        """Each speaks for itself, and gets a second. One that does not is there all the same."""
        said, found = self.ask_all(self.ids(), 1, do="get"), []
        for id in sorted(said):
            told = said[id]
            if told is None:
                found.append(self.left(id))
            elif isinstance(told, dict) and told.get("no") == "gone":  # it is just ending
                continue
            elif isinstance(told, NoAnswer) or "no" in told:
                found.append(self.silent(id))
            else:
                try:
                    found.append(self.record(id, told))
                except NoAnswer:
                    found.append(self.silent(id))
        return {"terminals": [each for each in found if each]}, True
