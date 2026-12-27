require "ISUI/ISPanel"
require "ISUI/ISButton"

local StatusPanel = ISPanel:derive("PZOptPreloaderStatusPanel")
PZOptPreloaderStatusPanel = StatusPanel

-- Reserve both lists at their full height, including when there are no messages.
local PRELOADER_ROWS, PZO_ROWS = 3, 3
local MIN_INSET, MIN_MARGIN = 4, 6
local function round(value)
    return math.floor(value + 0.5)
end

local function label(text, font)
    local manager = getTextManager()
    return {text = text, font = font, width = manager:MeasureStringX(font, text),
        height = math.max(1, manager:getFontHeight(font))}
end

local function scaledWidth(item, lineHeight)
    return math.ceil(item.width * lineHeight / item.height)
end

local function fit(item, width, height, lineHeight)
    item.zoom = math.min(lineHeight / item.height, (width - 4) / math.max(1, item.width))
    item.x = round((width - item.width * item.zoom) / 2)
    item.y = round((height - item.height * item.zoom) / 2)
end

local function drawLabel(control, item, x, y, color)
    control:drawTextZoomed(item.text, x + item.x, y + item.y, item.zoom,
        color, color, color, 1, item.font)
end

local function drawSettings(button)
    local shade = button.pressed and 0.65 or (button.mouseOver and 0.95 or 0.82)
    button:drawRect(0, 0, button.width, button.height, 1, shade, shade, shade)
    button:drawRectBorder(0, 0, button.width, button.height, 1, 0.38, 0.38, 0.38)
    button:drawRect(1, 1, button.width - 2, 1, 1, 1, 1, 1)
    drawLabel(button, button.caption, 0, 0, 0)
end

function StatusPanel:createChildren()
    ISPanel.createChildren(self)
    -- Quit uses UIFont.Large. Keep at least the stock 16 px small line,
    -- and increase it for players using larger menu fonts.
    self.minLine = math.max(16, round(getTextManager():getFontHeight(UIFont.Large) * 0.44))
    self.title = label("PZ Opt Preloader", UIFont.Medium)
    self.status = label(getText("IGUI_PZOptPreloader_Status"), UIFont.Small)
    self.pzo = label(getText("IGUI_PZOptPreloader_PzoStatus"), UIFont.Small)
    local caption = label(getText("IGUI_PZOptPreloader_Settings"), UIFont.Small)
    local button = ISButton:new(0, 0, 1, 1, caption.text, self, StatusPanel.openSettings)
    button:initialise()
    button.caption = caption
    button.prerender = drawSettings
    button.render = function() end
    self.settings = button
    self:addChild(button)
end

function StatusPanel:openSettings()
    self.showSetup(true)
end

function StatusPanel:updateScale(sw, sh)
    if self.sw == sw and self.sh == sh then return end
    self.sw, self.sh = sw, sh
    local resolution = math.min(sw / 3840, sh / 2160)
    self.scale = math.max(0.7, math.sqrt(resolution))
    self.line = self.minLine + round(math.max(0, resolution - 1 / 3) * 7)
    -- Reserve the full translated caption at the same scale used to draw it.
    self.buttonWidth = scaledWidth(self.settings.caption, self.line) + round(16 * self.scale)
    self.minInner = math.max(self.buttonWidth, scaledWidth(self.title, self.minLine) + 4,
        scaledWidth(self.status, self.line) + 4, scaledWidth(self.pzo, self.line) + 4)
    self.minColumn = self.minInner + 2 * (MIN_INSET + MIN_MARGIN)
    self.column = nil
end

function StatusPanel:layout(column, bottom)
    if self.column == column and self.bottom == bottom then return end
    self.column, self.bottom = column, bottom
    local margin = math.max(MIN_MARGIN, math.min(round(column * 0.12),
        math.floor((column - self.minInner) / 2) - MIN_INSET))
    local width = column - 2 * margin
    local scale, line = self.scale, self.line
    local row = math.max(line, round(26 * scale))
    local header = math.max(round(45 * scale), line + 12)
    local gap = round(9 * scale)
    self.inset = math.max(MIN_INSET, math.min(round(width * 0.055), round(18 * scale),
        math.floor((width - self.minInner) / 2)))
    self.innerWidth = width - 2 * self.inset
    self.firstY = header
    self.firstHeight = (1 + PRELOADER_ROWS) * row + round(14 * scale)
    self.secondY = self.firstY + self.firstHeight + gap
    self.secondHeight = (1 + PZO_ROWS) * row + round(14 * scale)
    self.captionHeight = line + round(10 * scale)
    local button = self.settings
    local buttonWidth = math.min(self.innerWidth, math.max(round(187 * scale), self.buttonWidth))
    local buttonHeight = math.max(line + 4, round(31 * scale))
    local buttonY = self.secondY + self.secondHeight + round(14 * scale)
    local height = buttonY + buttonHeight + round(13 * scale)
    self:setWidth(width)
    self:setHeight(height)
    self:setX(margin - self.parent:getAbsoluteX())
    self:setY(bottom - height - self.parent:getAbsoluteY())
    button:setWidth(buttonWidth)
    button:setHeight(buttonHeight)
    button:setX(round((width - buttonWidth) / 2))
    button:setY(buttonY)
    fit(self.title, self.innerWidth, header, round(1.33 * line))
    fit(self.status, self.innerWidth, self.captionHeight, line)
    fit(self.pzo, self.innerWidth, self.captionHeight, line)
    fit(button.caption, buttonWidth, buttonHeight, line)
end

function StatusPanel:drawList(y, height, caption)
    self:drawRect(self.inset, y, self.innerWidth, height, 1, 0, 0, 0)
    self:drawRectBorder(self.inset, y, self.innerWidth, height, 1, 0.68, 0.68, 0.68)
    drawLabel(self, caption, self.inset, y, 1)
end

function StatusPanel:prerender()
    self:drawRect(0, 0, self.width, self.height, 1, 0.095, 0.09, 0.09)
    self:drawRectBorder(0, 0, self.width, self.height, 1, 0.4, 0.4, 0.4)
    drawLabel(self, self.title, self.inset, 0, 1)
    self:drawList(self.firstY, self.firstHeight, self.status)
    self:drawList(self.secondY, self.secondHeight, self.pzo)
end

-- Vanilla and PZO finish placing the logo and menu in prerender. Follow the
-- actual Quit control, including its row padding, before the children draw.
local function sync(menu)
    local panel = menu.pzoptPreloaderStatus
    local list, quit = menu.bottomPanel, menu.exitOption
    if menu.inGame or not list or not quit or not list:isVisible() or not quit:isVisible() then
        if panel and panel:isVisible() then panel:setVisible(false) end
        return
    end
    if not panel then
        panel = StatusPanel:new(0, 0, 1, 1)
        panel:initialise()
        menu:addChild(panel)
        menu.pzoptPreloaderStatus = panel
    end
    local core = getCore()
    local sw, sh = core:getScreenWidth(), core:getScreenHeight()
    panel:updateScale(sw, sh)
    local column = round(quit:getAbsoluteX())
    -- Move only by the missing width, keeping the right edge on screen.
    if column < panel.minColumn then
        local shift = math.min(panel.minColumn - column, sw - list:getAbsoluteRight() - 12)
        if shift > 0 then
            list:setX(list:getX() + shift)
            column = round(quit:getAbsoluteX())
        end
    end
    panel:layout(column, round(quit:getAbsoluteBottom()))
    if not panel:isVisible() then panel:setVisible(true) end
end

function StatusPanel.install(showSetup)
    StatusPanel.showSetup = showSetup
    if not MainScreen or not MainScreen.prerender or MainScreen.pzoptPreloaderStatusHook then return end
    local previous = MainScreen.prerender
    local function finish(menu, ...)
        sync(menu)
        return ...
    end
    MainScreen.prerender = function(menu, ...)
        return finish(menu, previous(menu, ...))
    end
    MainScreen.pzoptPreloaderStatusHook = true
end
