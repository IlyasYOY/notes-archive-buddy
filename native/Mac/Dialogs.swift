import SwiftUI

struct DialogView: View {
    @Environment(Notebook.self) var book
    let dialog: Dialog

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Group {
                switch dialog {
                case .settings:
                    if let archive = book.archive { SettingsForm(archive: archive) }
                case .book(let id, let moving):
                    BookForm(id: id, value: id.flatMap { book.archive?.books[$0] }, moving: moving)
                case .number(let leaf):
                    NumberForm(leaf: leaf)
                case .photo(let data, let preview):
                    PhotoForm(data: data, preview: preview)
                case .versions(let leaf):
                    VersionsForm(leaf: leaf)
                case .recognize(let leaves, let batch):
                    ReadingForm(leaves: leaves, batch: batch)
                case .unsaved(let record):
                    VStack(alignment: .leading, spacing: 12) {
                        Text(tr("Не удалось сохранить ответ")).font(.title3.weight(.semibold))
                        Text(tr("Скопируй текст до закрытия окна. Очередь остановлена."))
                        MarkdownSource(text: record.text).background(Color.wash).frame(height: 250)
                        HStack {
                            CopyButton(text: record.text)
                            Spacer()
                            Button(tr("Закрыть")) { book.dialog = nil }
                        }
                    }.padding(20).frame(width: 500)
                }
            }.disabled(book.busy != nil)
        }
        .background(Color.sheet)
        .overlay(alignment: .topTrailing) {
            if book.busy != nil { ProgressView().controlSize(.small).padding(14) }
        }
        .alert(tr("Не удалось завершить действие"), isPresented: Binding(
            get: { book.problem != nil && book.dialog != nil },
            set: { if !$0 { book.problem = nil } }
        )) {
            Button(tr("Закрыть")) { book.problem = nil }
        } message: {
            Text(tr(book.problem ?? ""))
        }
    }
}

struct DialogButtons: View {
    @Environment(Notebook.self) var book
    var save = tr("Сохранить")
    var allowed = true
    var cancel: (() -> Void)?
    var submit: () -> Void
    var body: some View {
        HStack {
            Spacer()
            Button(tr("Отмена")) {
                if let cancel { cancel() } else { book.dialog = nil }
            }.keyboardShortcut(.cancelAction)
            Button(save, action: submit).keyboardShortcut(.defaultAction)
                .buttonStyle(.borderedProminent).disabled(!allowed)
        }.controlSize(.large)
    }
}

private struct PromptField: View {
    @Binding var text: String
    let height: CGFloat
    var body: some View {
        TextEditor(text: $text)
            .font(.system(size: 13)).scrollContentBackground(.hidden).padding(7)
            .frame(height: height)
            .background(Color.wash, in: RoundedRectangle(cornerRadius: 8))
            .overlay { RoundedRectangle(cornerRadius: 8).stroke(Color.faint) }
    }
}

private struct SettingsForm: View {
    @Environment(Notebook.self) var book
    let archive: Archive
    @ViewState private var model: String
    @ViewState private var effort: String
    @ViewState private var fast: Bool
    @ViewState private var prompt: String
    @ViewState private var key = ""
    @ViewState private var status = "Проверяем наличие ключа…"

    init(archive: Archive) {
        self.archive = archive
        _model = ViewState(initialValue: archive.model)
        _effort = ViewState(initialValue: archive.effort)
        _fast = ViewState(initialValue: archive.fast)
        _prompt = ViewState(initialValue: archive.default)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text(tr("Настройки")).font(.title2.weight(.semibold))
                Spacer()
                Picker(tr("Язык"), selection: Binding(
                    get: { UIString.shared.preference },
                    set: { UIString.shared.select($0, defaults: book.defaults) }
                )) {
                    Text(tr("Системный")).tag(InterfaceLanguage.system)
                    Text(verbatim: "English").tag(InterfaceLanguage.en)
                    Text(verbatim: "Русский").tag(InterfaceLanguage.ru)
                }
                .pickerStyle(.segmented).fixedSize()
                .accessibilityIdentifier("interface-language")
                #if NAB_TESTS
                    .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: {
                        NativeTests.languagePicker = $0
                    }
                #endif
            }
            Divider()
            HStack {
                Text(tr("Ключ OpenAI API")).fontWeight(.medium)
                Spacer()
                Text(tr(status)).font(.callout).foregroundStyle(Color.dimmed)
            }
            SecureField(tr("Новый ключ sk-…"), text: $key)
                .textFieldStyle(.roundedBorder).controlSize(.large)
            Text(tr("Ключ хранится в Связке ключей этого Mac. Оставь поле пустым, чтобы сохранить прежний ключ."))
                .font(.callout).foregroundStyle(Color.dimmed).fixedSize(horizontal: false, vertical: true)
            HStack(spacing: 14) {
                Picker(tr("Модель"), selection: $model) {
                    ForEach(archive.models.keys.sorted(), id: \.self) { id in
                        Text(archive.models[id]?.label ?? id).tag(id)
                    }
                }
                .onChange(of: model) { _, new in
                    if archive.models[new]?.efforts.contains(effort) != true { effort = "medium" }
                }
                Picker(tr("Рассуждение"), selection: $effort) {
                    ForEach(archive.models[model]?.efforts ?? [], id: \.self) { value in
                        Text(effortLabel(value)).tag(value)
                    }
                }.fixedSize()
            }
            HStack {
                Toggle("Fast", isOn: $fast)
                Text(tr("Ускоренный ответ может стоить дороже.")).foregroundStyle(Color.dimmed).font(.callout)
            }
            Divider()
            HStack {
                Text(tr("Общая инструкция")).fontWeight(.medium)
                Spacer()
                Text(tr("Необязательно")).font(.callout).foregroundStyle(Color.dimmed)
            }
            PromptField(text: $prompt, height: 100)
                .accessibilityLabel(tr("Общая инструкция"))
                .accessibilityIdentifier("general-instructions")
            DialogButtons {
                var args: [String: Any] = [
                    "action": "default", "model": model, "effort": effort, "fast": fast, "prompt": prompt,
                ]
                if !key.isEmpty { args["apiKey"] = key }
                book.saveSettings(args)
            }
        }
        .padding(24).frame(width: 560)
        .task {
            do {
                let reply = try await book.processor.call("key-status", as: KeyStatus.self)
                status = reply.configured ? "Сохранён в Связке ключей" : "Пока не добавлен"
            } catch { status = "Связка ключей недоступна" }
        }
    }
}

private struct BookForm: View {
    @Environment(Notebook.self) var book
    let id: String?
    let moving: [Leaf]
    @ViewState private var name: String
    @ViewState private var prompt: String
    @ViewState private var color: String
    private let colors = [
        ("moss", tr("Зелёный")), ("clay", tr("Терракотовый")), ("blue", tr("Синий")),
        ("plum", tr("Сливовый")), ("honey", tr("Медовый")), ("sand", tr("Песочный")),
    ]

    init(id: String?, value: Book?, moving: [Leaf]) {
        self.id = id
        self.moving = moving
        _name = ViewState(initialValue: value?.name ?? "")
        _prompt = ViewState(initialValue: value?.prompt ?? "")
        _color = ViewState(initialValue: value?.color ?? "moss")
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text(id == nil ? tr("Новая тетрадь") : tr("Изменить тетрадь")).font(.title2.weight(.semibold))
            HStack(spacing: 18) {
                BookIcon(color: color, edge: 73)
                VStack(alignment: .leading, spacing: 10) {
                    TextField(tr("Название"), text: $name).textFieldStyle(.roundedBorder).controlSize(.large)
                    HStack(spacing: 11) {
                        ForEach(colors, id: \.0) { item in
                            Button {
                                color = item.0
                            } label: {
                                Circle().fill(Color.cover(item.0)).frame(width: 24, height: 24)
                                    .overlay {
                                        if color == item.0 {
                                            Image(systemName: "checkmark").foregroundStyle(.white).fontWeight(.bold)
                                        }
                                    }
                            }.buttonStyle(.plain).accessibilityLabel(item.1).help(item.1)
                        }
                    }
                }
            }
            Text(
                moving.isEmpty
                    ? tr("Обложкой можно сделать любой лист в тетради через меню листа.")
                    : tr("В новую тетрадь перенесём %@.", leafCount(moving.count))
            )
            .font(.callout).foregroundStyle(Color.dimmed).fixedSize(horizontal: false, vertical: true)
            Divider()
            HStack {
                Text(tr("Инструкция для распознавания")).fontWeight(.medium)
                Spacer()
                Menu(tr("Шаблоны")) {
                    Button("Bullet Journal") {
                        prompt =
                            "Сохраняй маркеры задач, переносы, вложенность списков и зачёркивания. Возле Datum может быть дата в формате ДД.ММ. Не добавляй год. Сохраняй видимые номера страниц и ссылки в оглавлении. Отличай печатную разметку от записей и штампов."
                    }
                    Button(tr("Испанский словарь")) {
                        prompt =
                            "Сохраняй пары испанских слов и русских переводов, артикли, род, примеры и порядок колонок. Различай n и ñ, сохраняй ударения, ¿ и ¡. Не дописывай отсутствующие переводы и не исправляй ошибки."
                    }
                }.fixedSize()
            }
            PromptField(text: $prompt, height: 110)
            Text(tr("Необязательно. Дополняет общую инструкцию для листов этой тетради."))
                .font(.callout).foregroundStyle(Color.dimmed).fixedSize(horizontal: false, vertical: true)
            DialogButtons(
                save: moving.isEmpty ? (id == nil ? tr("Создать") : tr("Сохранить")) : tr("Создать и перенести"),
                allowed: !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ) {
                var args = ["action": "book", "name": name, "prompt": prompt, "color": color]
                args["book"] = id
                book.saveSettings(args, moving: moving)
            }
        }.padding(24).frame(width: 475)
    }
}

private struct NumberForm: View {
    @Environment(Notebook.self) var book
    let leaf: Leaf
    @ViewState private var number: String

    init(leaf: Leaf) {
        self.leaf = leaf
        _number = ViewState(initialValue: leaf.info.number ?? "")
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text(tr("Номер листа")).font(.title3.weight(.semibold))
            TextField(tr("Без номера"), text: $number).textFieldStyle(.roundedBorder).controlSize(.large)
            Text(tr("До шести цифр. Оставь поле пустым, если номер неизвестен."))
                .foregroundStyle(Color.dimmed).fixedSize(horizontal: false, vertical: true)
            DialogButtons {
                let value: Any = number.isEmpty ? NSNull() : number as Any
                book.edit("number", [leaf], fields: ["number": value])
            }
        }.padding(22).frame(width: 350)
    }
}

private struct ReadingForm: View {
    @Environment(Notebook.self) var book
    let leaves: [Leaf]
    let batch: Bool
    @ViewState private var plan: ReadingPlan?
    @ViewState private var errorText: String?

    var body: some View {
        let eligible = ReadingPlan.eligible(leaves, batch: batch)
        VStack(alignment: .leading, spacing: 14) {
            Text(tr("Распознать %@?", leafCount(eligible.count))).font(.title2.weight(.semibold))
            HStack(spacing: 18) {
                if let first = eligible.first {
                    Thumbnail(leaf: first).frame(width: 100, height: 132)
                }
                VStack(alignment: .leading, spacing: 8) {
                    if let a = book.archive {
                        Text((a.models[a.model]?.label ?? a.model) + " · " + effortLabel(a.effort) + (a.fast ? " · Fast" : ""))
                            .fontWeight(.medium)
                    }
                    Text(
                        tr("Платный запрос в OpenAI. Отправляем по одному скану с инструкциями. Общий оригинал остаётся на Mac.")
                    )
                    if batch {
                        Text(tr("В очереди только листы без ответа. Можно остановить после текущего запроса."))
                            .foregroundStyle(Color.dimmed)
                    }
                }.fixedSize(horizontal: false, vertical: true)
            }
            if let errorText { Text(tr(errorText)).foregroundStyle(Color.warn) }
            HStack {
                if plan == nil && errorText == nil {
                    ProgressView().controlSize(.small)
                    Text(tr("Проверяем сканы…")).foregroundStyle(Color.dimmed)
                }
                Spacer()
                Button(tr("Отмена")) { book.dialog = nil }.keyboardShortcut(.cancelAction)
                Button(tr("Распознать")) { if let plan { book.recognize(plan) } }
                    .buttonStyle(.borderedProminent).disabled(plan == nil)
            }.controlSize(.large)
        }
        .padding(24).frame(width: 480)
        .task {
            do { plan = try await book.planReading(leaves, batch: batch) } catch {
                if !Task.isCancelled { errorText = error.localizedDescription }
            }
        }
    }
}
