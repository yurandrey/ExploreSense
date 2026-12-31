// SPDX-License-Identifier: GPL-3.0-or-later
import QtQuick
import QtQuick.Controls
import QtQuick.Layouts
import ExploreSense.Prototype 1.0

ApplicationWindow {
    id: root
    width: 1050
    height: 720
    visible: true
    title: "ExploreSense — Qt Quick prototype"
    readonly property bool wide: width >= 760
    color: "#16211f"

    GridLayout {
        anchors.fill: parent
        columns: root.wide ? 2 : 1
        rowSpacing: 0
        columnSpacing: 0

        Item {
            Layout.fillWidth: true
            Layout.fillHeight: true
            Layout.minimumHeight: 200

            MapSurface {
                id: map
                objectName: "map"
                anchors.fill: parent
                MouseArea {
                    anchors.fill: parent
                    property real lastX: 0
                    property real lastY: 0
                    onPressed: function(mouse) { lastX = mouse.x; lastY = mouse.y }
                    onPositionChanged: function(mouse) {
                        if (pressed) {
                            map.pan(mouse.x-lastX, mouse.y-lastY)
                            lastX=mouse.x; lastY=mouse.y
                        }
                    }
                    onWheel: function(wheel) {
                        map.zoom(Math.pow(2,wheel.angleDelta.y/120),wheel.x,wheel.y)
                        wheel.accepted=true
                    }
                }
                PinchHandler {
                    target: null
                    property real previousScale: 1
                    property real previousRotation: 0
                    onActiveChanged: {
                        previousScale=1
                        previousRotation=0
                    }
                    onActiveScaleChanged: {
                        if (active) {
                            map.zoom(activeScale/previousScale,centroid.position.x,centroid.position.y)
                            previousScale=activeScale
                        }
                    }
                    onActiveRotationChanged: {
                        if (active) {
                            map.rotate(activeRotation-previousRotation)
                            previousRotation=activeRotation
                        }
                    }
                }
            }
            Rectangle {
                anchors.top: parent.top
                anchors.left: parent.left
                anchors.margins: 12
                radius: 8
                color: "#dd20312e"
                width: sourceLabel.implicitWidth+20
                height: sourceLabel.implicitHeight+14
                Label {
                    id: sourceLabel
                    anchors.centerIn: parent
                    text: map.sourceName
                    color: "white"
                }
            }
            Column {
                anchors.right: parent.right
                anchors.top: parent.top
                anchors.margins: 12
                spacing: 6
                Button { text: "+"; width: 48; height: 48; onClicked: map.zoom(2,map.width/2,map.height/2) }
                Button { text: "−"; width: 48; height: 48; onClicked: map.zoom(.5,map.width/2,map.height/2) }
                Button {
                    id: rotateButton
                    width: 48; height: 48
                    Accessible.name: "Повернуть карту на 15 градусов"
                    onClicked: map.rotate(15)
                    // Do not depend on a system font containing U+21BB.
                    contentItem: Canvas {
                        onPaint: {
                            var ctx = getContext("2d")
                            ctx.clearRect(0, 0, width, height)
                            var x = width / 2, y = height / 2
                            var r = Math.min(width, height) * 0.29
                            ctx.strokeStyle = rotateButton.palette.buttonText
                            ctx.lineWidth = 2
                            ctx.lineCap = "round"
                            ctx.lineJoin = "round"
                            ctx.beginPath()
                            ctx.arc(x, y, r, Math.PI / 2, 2 * Math.PI, false)
                            ctx.stroke()
                            ctx.beginPath()
                            ctx.moveTo(x + r - 4, y - 4)
                            ctx.lineTo(x + r, y)
                            ctx.lineTo(x + r + 4, y - 4)
                            ctx.stroke()
                        }
                        onWidthChanged: requestPaint()
                        onHeightChanged: requestPaint()
                    }
                }
            }
        }
        Rectangle {
            color: "#263a35"
            Layout.fillWidth: !root.wide
            Layout.fillHeight: root.wide
            Layout.preferredWidth: root.wide ? 290 : -1
            Layout.preferredHeight: root.wide ? -1 : 205
            ScrollView {
                id: toolScroll
                anchors.fill: parent
                anchors.margins: 12
                contentWidth: availableWidth
                ColumnLayout {
                    width: toolScroll.availableWidth
                    spacing: 10
                    Label { text: "ExploreSense"; font.pixelSize: 22; font.bold: true; color: "white" }
                    Label {
                        text: map.graphicsStatus + "\nGPU-копии: " + map.presentedFrames + " · Запуски: " + map.sourceStarts
                        color: "#c9dfd6"; wrapMode: Text.Wrap; Layout.fillWidth: true
                    }
                    Label {
                        text: "Поворот (команды): " + map.rotationCommandDegrees.toFixed(1) + "° · " + map.rotationCommandCount
                        color: "#c9dfd6"; wrapMode: Text.Wrap; Layout.fillWidth: true
                    }
                    Button { text: "Пересоздать источник"; Layout.fillWidth: true; onClicked: map.recreateSource() }
                    Label {
                        visible: map.sourceName.indexOf("Drape") === 0
                        text: map.realMapReady ? "World и WorldCoasts загружены" : "Ожидание карты"
                        color: "#c9dfd6"; wrapMode: Text.Wrap; Layout.fillWidth: true
                    }
                    Label { text: "Общий интерфейс · Qt Quick"; color: "#c9dfd6"; wrapMode: Text.Wrap; Layout.fillWidth: true }
                    TextField { placeholderText: "Название точки"; Layout.fillWidth: true; Accessible.name: "Название точки" }
                    TextArea { text: "Проверка кириллицы и ввода"; wrapMode: TextEdit.Wrap; Layout.fillWidth: true; Layout.preferredHeight: 76 }
                    Label { text: "Масштаб интерфейса и расположение панелей зависят от размера окна."; wrapMode: Text.Wrap; color: "#c9dfd6"; Layout.fillWidth: true }
                    Label { text: "Эксперимент. Данные не сохраняются."; color: "#c9dfd6"; wrapMode: Text.Wrap; Layout.fillWidth: true }
                }
            }
        }
    }
}
