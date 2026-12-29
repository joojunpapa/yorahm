# Another session system in the place of hc: each function says what stands in a file of its name, {} without one, and notes that it was asked.
import json
import os


class Noted(System):
    name, letter = "noted", "n"
    can = ["read", "type", "start", "kill", "remove", "label"]

    def said(self, name):
        with open(os.path.join(HOME, "asked.txt"), "a") as f:
            f.write(name + "\n")
        reply = os.path.join(HOME, name + ".json")
        if not os.path.exists(reply):
            return {}, True
        with open(reply, encoding="utf-8") as f:
            return json.load(f), True

    def here(self):
        return self.said("here")

    def list(self):
        return self.said("list")

    def get(self, id):
        return self.said("get")

    def read(self, id, lines=0):
        return self.said("read")

    def quiet(self, id):
        return self.said("quiet")

    def keys(self, id, names, mark=None, still=None):
        if still and not still():
            return no("changed")
        reply = os.path.join(HOME, "read.json")
        if "enter" in names and getattr(self, "before", None):  # it takes what was pasted
            with open(reply, "w", encoding="utf-8") as f:
                f.write(self.before)
        return self.said("keys")

    def paste(self, id, text, mark=None, still=None):
        if still and not still():
            return no("changed")
        reply = os.path.join(HOME, "read.json")
        if os.path.exists(reply):
            with open(reply, encoding="utf-8") as f:
                self.before = f.read()
            data = json.loads(self.before)
            if text.endswith(".jpg"):  # an agent that takes it as a picture
                rows = data["text"].split("\n")
                at = next(i for i in range(len(rows) - 1, -1, -1) if rows[i].lstrip()[:1] in ("\u276f", "\u203a", ">"))
                if rows[at].lstrip()[0] == ">":
                    rows.insert(at - 1, "  \u25b8 \U0001f4ce 1 media attached (file, 2 KB, image/png)  (ctrl+o to expand)")
                else:
                    rows[at] = rows[at].lstrip()[0] + " [Image #1]"
                data["text"] = "\n".join(rows)
                with open(reply, "w", encoding="utf-8") as f:
                    json.dump(data, f)
                return self.said("paste")
            if isinstance(data, dict) and isinstance(data.get("text"), str):
                lines = data["text"].split("\n")
                placed = False
                for idx in range(len(lines) - 1, -1, -1):
                    s = lines[idx].lstrip()
                    if s.startswith(("\u276f", "\u203a", ">")):
                        mark = s[0]
                        lines[idx] = lines[idx][:lines[idx].index(mark) + 1] + " " + text
                        placed = True
                        break
                data["text"] = "\n".join(lines) if placed else data["text"] + text
                with open(reply, "w", encoding="utf-8") as f:
                    json.dump(data, f)
        return self.said("paste")

    def named(self, name):
        now, ok = self.said("named")
        return now if now.get("address") else None

    def start(self, name, folder):
        return self.said("start")

    def kill(self, id):
        return self.said("kill")

    def remove(self, id):
        return self.said("rm")

    def label(self, id, name, value):
        return self.said("label")
