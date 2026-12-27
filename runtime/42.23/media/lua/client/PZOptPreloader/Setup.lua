require "ISUI/ISPanel"
require "ISUI/ISButton"
require "ISUI/ISRichTextPanel"
require "ISUI/ISProgressBar"
require "PZOptPreloader/Status"

local SetupPanel = ISPanel:derive("PZOptPreloaderSetupPanel")
local activePanel
local dismissedThisSession = false
local prefix = "IGUI_PZOptPreloader_Setup_"

local function plainText(value)
    return tostring(value or ""):gsub("<", "["):gsub(">", "]"):gsub("\n", " <LINE> ")
end

function SetupPanel:new(bridge, overview)
    local core = getCore()
    local width = math.floor(core:getScreenWidth() * 0.5)
    local height = math.floor(core:getScreenHeight() * 0.5)
    local panel = ISPanel.new(self, (core:getScreenWidth() - width) / 2,
        (core:getScreenHeight() - height) / 2, width, height)
    panel.bridge = bridge
    panel.backgroundColor = {r = 0.08, g = 0.08, b = 0.08, a = 0.98}
    panel.title = getText(prefix .. "Title")
    panel.overview = overview
    if not overview then
        panel.targetPath = bridge.target()
        panel.updateMode = bridge.isUpdate()
    end
    panel.screenWidth = core:getScreenWidth()
    panel.screenHeight = core:getScreenHeight()
    return panel
end

function SetupPanel:createChildren()
    ISPanel.createChildren(self)
    local fontHeight = getTextManager():getFontHeight(UIFont.Small)
    local buttonHeight = math.max(30, fontHeight + 12)
    self.buttonHeight = buttonHeight
    self.smallFontHeight = fontHeight
    local textTop = math.max(46, 15 + getTextManager():getFontHeight(UIFont.Medium) + 12)
    self.description = ISRichTextPanel:new(16, textTop, self.width - 32, 32)
    self.description:initialise()
    self.description.autosetheight = false
    self.description.background = false
    self.description.clip = true
    self.description:addScrollBars()
    self:addChild(self.description)
    if self.overview then
        self.description.text = self.overview
        self.closeButton = ISButton:new(16, 0, self.width - 32, buttonHeight,
            getText(prefix .. "Close"), self, SetupPanel.onClose)
        self.closeButton:initialise()
        self:addChild(self.closeButton)
        self:layoutControls()
        return
    end
    self.progressBar = ISProgressBar:new(16, 0, self.width - 32, math.max(28, fontHeight + 4), "", UIFont.Small)
    self.progressBar:initialise()
    self:addChild(self.progressBar)
    local function button(key, callback, completionAction)
        local function click(panel)
            if not completionAction and panel.bridge.state() == "complete" then
                panel:refresh()
                return
            end
            callback(panel)
        end
        local control = ISButton:new(16, 0, self.width - 32, buttonHeight,
            getText(prefix .. key), self, click)
        control:initialise()
        self:addChild(control)
        return control
    end
    self.disableButton = button(self.updateMode and "Later" or "Disable", SetupPanel.onPrimary)
    self.manualButton = button("ManualButton", SetupPanel.onManual)
    self.autoButton = button(self.updateMode and "UpdateButton" or "AutoButton", SetupPanel.onAutomatic)
    self.unverifiedButton = button("TryLatest", SetupPanel.onUnverified)
    self.keepButton = button("KeepPrevious", SetupPanel.onKeepPrevious)
    self.closeButton = button("Close", SetupPanel.onClose, true)
    self.restartButton = button("CloseAndRestart", SetupPanel.onRestart, true)
    self:refresh()
end

function SetupPanel:centerWindow(width, height)
    self:setWidth(width)
    self:setHeight(height)
    self:setX(math.floor((self.screenWidth - width) / 2))
    self:setY(math.floor((self.screenHeight - height) / 2))
end

function SetupPanel:layoutControls()
    if self.overview then
        local titleWidth = getTextManager():MeasureStringX(UIFont.Medium, self.title)
        local width = math.min(self.screenWidth - 40, math.max(math.floor(self.screenWidth * 0.5), titleWidth + 32))
        local height = math.max(math.floor(self.screenHeight * 0.5),
            self.description.y + self.smallFontHeight * 2 + self.buttonHeight + 26)
        self:centerWindow(width, height)
        self.closeButton:setWidth(width - 32)
        self.closeButton:setY(height - 16 - self.buttonHeight)
        self.description:setWidth(width - 32)
        self.description:setHeight(self.closeButton.y - self.description.y - 10)
        self.description:paginate()
        return
    end
    local key = self.screenWidth .. ":" .. self.screenHeight .. self.title
        .. tostring(self.unverifiedButton:getIsVisible()) .. tostring(self.keepButton:getIsVisible())
        .. self.autoButton.title .. self.manualButton.title .. self.disableButton.title
        .. self.keepButton.title .. self.unverifiedButton.title .. self.closeButton.title .. tostring(self.complete)
    if key == self.lastLayout then return end
    self.lastLayout = key
    local padding, gap = 16, 6
    local width = math.floor(self.screenWidth * 0.5)
    width = math.max(width, getTextManager():MeasureStringX(UIFont.Medium, self.title) + padding * 2)
    local controls = {self.autoButton, self.manualButton, self.unverifiedButton,
        self.keepButton, self.disableButton, self.closeButton, self.restartButton}
    local widths = {}
    for _, control in ipairs(controls) do
        if control:getIsVisible() then
            widths[control] = getTextManager():MeasureStringX(UIFont.Small, control.title) + 24
            width = math.max(width, widths[control] + padding * 2)
        end
    end
    if self.complete then
        width = math.max(width, 2 * math.max(widths[self.closeButton], widths[self.restartButton]) + gap + padding * 2)
    end
    width = math.min(width, self.screenWidth - 40)
    local innerWidth = width - padding * 2
    local halfWidth = math.floor((innerWidth - gap) / 2)
    local rows = {}
    local function single(control) rows[#rows + 1] = {control} end
    local function pair(left, right)
        if widths[left] <= halfWidth and widths[right] <= halfWidth then
            rows[#rows + 1] = {left, right}
        else
            single(left)
            single(right)
        end
    end
    if self.complete then
        rows[1] = {self.closeButton, self.restartButton}
    else
        pair(self.autoButton, self.manualButton)
        if self.unverifiedButton:getIsVisible() then single(self.unverifiedButton) end
        if self.keepButton:getIsVisible() then
            if self.updateMode then pair(self.keepButton, self.disableButton)
            else single(self.keepButton); single(self.disableButton) end
        else
            single(self.disableButton)
        end
        single(self.closeButton)
    end
    local buttonsHeight = #rows * self.buttonHeight + (#rows - 1) * gap
    -- Retain a scrollable text viewport at small resolutions or large UI fonts.
    local minHeight = self.description.y + self.smallFontHeight * 2 + 10 + self.progressBar.height + 10 + buttonsHeight + padding
    local height = math.min(math.max(math.floor(self.screenHeight * 0.5), minHeight), self.screenHeight - 40)
    self:centerWindow(width, height)
    local buttonsY = height - padding - buttonsHeight
    for index, row in ipairs(rows) do
        for column, control in ipairs(row) do
            control:setWidth(#row == 1 and innerWidth or halfWidth)
            control:setX(padding + (column - 1) * (halfWidth + gap))
            control:setY(buttonsY + (index - 1) * (self.buttonHeight + gap))
        end
    end
    self.progressBar:setY(buttonsY - 10 - self.progressBar.height)
    self.progressBar:setWidth(innerWidth)
    local textHeight = self.progressBar.y - 10 - self.description.y
    local resized = self.description.width ~= innerWidth or self.description.height ~= textHeight
    self.description:setWidth(innerWidth)
    self.description:setHeight(textHeight)
    if resized then self.description:paginate() end
end

function SetupPanel:refresh()
    local bridge = self.bridge
    local state = bridge.state()
    self.complete = state == "complete"
    local issue = bridge.issue()
    local busy = bridge.busy()
    local detail = bridge.detail()
    local canKeep = not self.complete and bridge.canKeepPrevious()
    local previousVersion = bridge.previousVersion()
    local compatibleVersion = bridge.compatibleVersion()
    local unverifiedVersion = bridge.unverifiedVersion()
    local signature = state .. "\n" .. issue .. "\n" .. detail .. "\n" .. tostring(self.manual) .. tostring(canKeep)
        .. previousVersion .. compatibleVersion .. unverifiedVersion .. tostring(self.restartError)
    if signature ~= self.lastContent then
        self.lastContent = signature
        local key = state == "idle" and issue or state
        if state == "failed" and (issue == "noRelease" or issue == "rateLimit" or issue == "checksum" or issue == "busy") then
            key = issue
        end
        local text = plainText(getText(prefix .. key))
        if state ~= "complete" and state ~= "disabled" and state ~= "retained" and state ~= "rollback" then
            text = text .. " <BR> " .. plainText(getText(prefix .. (self.updateMode and "UpdateIntro" or "Intro")))
        end
        if self.updateMode then
            text = text .. " <BR> " .. plainText(getText(prefix .. "CompatibleVersions", bridge.installedVersion(), compatibleVersion))
            if not self.complete and unverifiedVersion ~= "" then
                text = text .. " <BR> " .. plainText(getText(prefix .. "Unverified", unverifiedVersion))
            end
        end
        text = text .. " <BR> " .. plainText(getText(prefix .. "Target")) .. " <LINE> " .. plainText(self.targetPath)
        if canKeep then text = text .. " <BR> " .. plainText(getText(prefix .. "PreviousAvailable", previousVersion)) end
        if self.manual and not self.complete then
            text = text .. " <BR> " .. plainText(getText(prefix .. "Manual"))
        end
        if self.complete and self.restartError then text = text .. " <BR> " .. plainText(getText(prefix .. "RestartFailed")) end
        if detail ~= "" and (state ~= "idle" or issue ~= "missing") then text = text .. " <BR> " .. plainText(detail) end
        self.description.text = text
        self.description:paginate()
    end
    local completed, total = bridge.completed(), bridge.total()
    local fraction = total > 0 and math.min(1, completed / total) or 0
    self.progressBar:setProgress(fraction)
    local progressText = ""
    if total > 0 then
        if state == "download" or state == "verify" then
            progressText = string.format("%d%%  (%.1f / %.1f MB)", fraction * 100, completed / 1048576, total / 1048576)
        else
            progressText = string.format("%d%%  (%d / %d)", fraction * 100, completed, total)
        end
    end
    self.progressBar:setText(progressText)
    self.disableButton:setVisible(not self.complete)
    self.manualButton:setVisible(not self.complete)
    self.autoButton:setVisible(not self.complete)
    self.disableButton:setEnable(not self.complete and state ~= "disabled" and not (self.updateMode and state == "publish"))
    if self.updateMode then
        local title = getText(prefix .. (busy and "CancelUpdate" or "Later"))
        if title ~= self.disableButton.title then self.disableButton:setTitle(title) end
    end
    self.manualButton:setEnable(not busy and not self.complete and state ~= "disabled")
    self.autoButton:setEnable(not busy and state ~= "complete" and state ~= "disabled" and state ~= "retained" and state ~= "rollback")
    self.unverifiedButton:setVisible(not self.complete and self.updateMode and unverifiedVersion ~= "")
    self.unverifiedButton:setEnable(not busy and state ~= "complete" and state ~= "disabled" and state ~= "retained" and state ~= "rollback")
    self.keepButton:setVisible(canKeep)
    self.keepButton:setEnable(canKeep and not busy)
    local closeTitle = getText(prefix .. (self.complete and "CloseAndContinue" or "Close"))
    if closeTitle ~= self.closeButton.title then self.closeButton:setTitle(closeTitle) end
    self.closeButton:setEnable(true)
    self.closeButton:setVisible(true)
    self.restartButton:setVisible(self.complete)
    self.restartButton:setEnable(self.complete and not busy)
    self:layoutControls()
end

function SetupPanel:update()
    ISPanel.update(self)
    local core = getCore()
    if self.screenWidth ~= core:getScreenWidth() or self.screenHeight ~= core:getScreenHeight() then
        self.screenWidth = core:getScreenWidth()
        self.screenHeight = core:getScreenHeight()
        self:layoutControls()
    end
    if self.overview then return end
    -- Poll scalar job state at most ten times per second; controls and text layout are retained.
    local now = getTimestampMs()
    if not self.nextRefresh or now >= self.nextRefresh then
        self.nextRefresh = now + 100
        self:refresh()
    end
end

function SetupPanel:prerender()
    ISPanel.prerender(self)
    self:drawTextCentre(self.title, self.width / 2, 15, 1, 1, 1, 1, UIFont.Medium)
end

function SetupPanel:onDisable()
    self.bridge.disable()
    self:refresh()
end

function SetupPanel:onPrimary()
    if not self.updateMode then return self:onDisable() end
    if self.bridge.busy() then
        self.bridge.cancelDownload()
        self:refresh()
    else
        self:onClose()
    end
end

function SetupPanel:onManual()
    self.manual = true
    self.bridge.openReleases()
    self:refresh()
end

function SetupPanel:onAutomatic()
    self.bridge.startDownload()
    self:refresh()
end

function SetupPanel:onKeepPrevious()
    self.bridge.keepPrevious()
    self:refresh()
end

function SetupPanel:onUnverified()
    self.bridge.startUnverifiedDownload()
    self:refresh()
end

function SetupPanel:onRestart()
    if self.bridge.state() ~= "complete" or self.bridge.busy() then return end
    if self.bridge.restartGame() then
        self:onClose()
    else
        self.restartError = true
        self:refresh()
    end
end

function SetupPanel:onClose()
    if not self.overview then
        dismissedThisSession = true
        self.bridge.dismiss()
    end
    self:removeFromUIManager()
    activePanel = nil
end

local function installationOverview(bridge)
    if not bridge then return plainText(getText("UI_restart_game_to_apply")) end
    if bridge.disabled() then return plainText(getText(prefix .. "disabled")) end
    local version = bridge.installedVersion()
    local text = ""
    if version ~= "" then
        text = plainText(getText("UI_WorkshopServerItemState_Installed") .. "  " .. version) .. " <BR> "
    end
    return text .. plainText(getText(prefix .. "Target")) .. " <LINE> " .. plainText(bridge.target())
end

local function showSetup(manual)
    if activePanel then
        if manual then activePanel:bringToTop() end
        return
    end
    local bridge = PZOptPreloader and PZOptPreloader.Installation
    local overview
    if manual then
        if not (bridge and bridge.reopenSetup and bridge.reopenSetup()) then
            overview = installationOverview(bridge)
        end
    elseif dismissedThisSession or not bridge or not bridge.needsSetup or not bridge.needsSetup() then
        return
    end
    activePanel = SetupPanel:new(bridge, overview)
    activePanel:initialise()
    activePanel:addToUIManager()
    activePanel:setCapture(false)
    activePanel:setAlwaysOnTop(true)
end

local wrappedMenuUpdate
local nextMenuCheck = 0
local function onMainMenuEnter()
    if PZOptPreloaderStatusPanel then PZOptPreloaderStatusPanel.install(showSetup) end
    showSetup()
    -- The bundled release check may finish after OnMainMenuEnter.
    if MainScreen and MainScreen.update and MainScreen.update ~= wrappedMenuUpdate then
        local previousUpdate = MainScreen.update
        wrappedMenuUpdate = function(self, ...)
            local result = previousUpdate(self, ...)
            local now = getTimestampMs()
            if now >= nextMenuCheck and not self.inGame and self:getIsVisible() then
                nextMenuCheck = now + 500
                showSetup()
            end
            return result
        end
        MainScreen.update = wrappedMenuUpdate
    end
end

Events.OnMainMenuEnter.Add(onMainMenuEnter)
